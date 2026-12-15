// Traces the camera ray and, where it hits, one shadow ray to the sun.
import color;
import sky;
import terrain;

// FrameUniforms writes this. Both matrices are relative to the camera position, as is the TLAS.
struct Frame
{
    float4x4 worldToClip;
    float4x4 clipToWorld;
    float3 sunDirection;
    // 0 without a sun, less than 1 in rain.
    float sunStrength;
    // sRGB
    float3 fogColor;
    uint hasSky;
    uint2 size;
    // Width of a pixel at distance 1.
    float pixelSpread;
    uint sunShadows;
    float sunIntensity;
    float ambientIntensity;
    float blockLightIntensity;
    float exposure;
};

[[vk::binding(0)]] ConstantBuffer<Frame> frame;
[[vk::binding(1)]] RaytracingAccelerationStructure scene;
[[vk::binding(2)]] StructuredBuffer<GeometryRecord> geometryRecords;
[[vk::binding(3)]] Sampler2D<float4> blockAtlas;
[[vk::binding(4)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> colorOutput;
[[vk::binding(5)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;

static const float MAX_DISTANCE = 4096;
// Vanilla's alpha thresholds.
static const float CUTOUT_ALPHA = 0.5;
static const float TRANSLUCENT_ALPHA = 0.1;

struct TerrainHit
{
    // MAX_DISTANCE when nothing was hit.
    float distance;
    uint record;
    uint triangle;
    float2 barycentrics;

    Surface surface()
    {
        return loadSurface(geometryRecords[record], triangle, barycentrics);
    }
};

// Texture times biome tint. `footprint` is the width of what one sample has to cover, 0 for the sharpest mip level.
float4 sampleTerrain(Surface surface, float footprint)
{
    uint width, height, levels;
    blockAtlas.GetDimensions(0, width, height, levels);
    float texels = footprint * surface.uvDensity * sqrt(float(width) * float(height));
    return blockAtlas.SampleLevel(surface.uv, log2(max(texels, 1))) * surface.tint;
}

// Both rays go through one RayQuery variable, because on RADV each further one slows the whole shader. `translucent`
// receives the nearest translucent surface on the way, if the mask includes them; it doesn't stop the ray.
void trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint flags, uint mask, float spread,
           out TerrainHit hit, out TerrainHit translucent)
{
    hit = {};
    hit.distance = MAX_DISTANCE;
    translucent = hit;

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    query.TraceRayInline(scene, flags | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, ray);
    while (query.Proceed())
    {
        TerrainHit candidate;
        candidate.distance = query.CandidateTriangleRayT();
        candidate.record = query.CandidateInstanceID() + query.CandidateGeometryIndex();
        candidate.triangle = query.CandidatePrimitiveIndex();
        candidate.barycentrics = query.CandidateTriangleBarycentrics();
        float alpha = sampleTerrain(candidate.surface(), candidate.distance * spread).a;

        if (geometryRecords[candidate.record].layer == LAYER_TRANSLUCENT)
        {
            if (alpha >= TRANSLUCENT_ALPHA && candidate.distance < translucent.distance)
                translucent = candidate;
        }
        else if (alpha >= CUTOUT_ALPHA)
        {
            query.CommitNonOpaqueTriangleHit();
        }
    }

    if (query.CommittedStatus() == COMMITTED_TRIANGLE_HIT)
    {
        hit.distance = query.CommittedRayT();
        hit.record = query.CommittedInstanceID() + query.CommittedGeometryIndex();
        hit.triangle = query.CommittedPrimitiveIndex();
        hit.barycentrics = query.CommittedTriangleBarycentrics();
    }
}

// Light on a surface. Sky and block light come from vanilla's light levels, only the sun is traced.
float3 illumination(Surface surface, float sunVisibility)
{
    float3 sun = sunLight(frame.sunDirection) * frame.sunStrength * frame.sunIntensity
        * max(dot(surface.normal, frame.sunDirection), 0) * sunVisibility;
    float3 ambient = (frame.hasSky != 0
        ? skyAmbient(surface.normal, frame.sunDirection) * surface.skyLight * surface.skyLight
        : srgbToLinear(frame.fogColor) * 0.5 + 0.03) * frame.ambientIntensity;
    float3 block = float3(1.0, 0.62, 0.32) * 0.8 * frame.blockLightIntensity * pow(surface.blockLight, 3);
    return sun + ambient + block + 0.004;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    // Row 0 is the bottom one, as in all of vanilla's targets. View bobbing moves the eye off the camera position.
    float2 ndc = (float2(pixel) + 0.5) / frame.size * 2 - 1;
    float4 eyePoint = mul(frame.clipToWorld, float4(0, 0, 1, 0));
    float4 farPoint = mul(frame.clipToWorld, float4(ndc, 0, 1));
    float3 eye = eyePoint.xyz / eyePoint.w;
    float3 direction = normalize(farPoint.xyz - eye * farPoint.w);

    RayQuery<RAY_FLAG_NONE> query;
    TerrainHit hit, translucentHit;
    trace(query, eye, direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_TRANSLUCENT, frame.pixelSpread, hit, translucentHit);

    float3 color;
    float depth = 0;
    if (hit.distance < MAX_DISTANCE)
    {
        Surface surface = hit.surface();
        float4 clip = mul(frame.worldToClip, float4(surface.position, 1));
        depth = clip.z / clip.w;

        float sunVisibility = 0;
        if (dot(surface.normal, frame.sunDirection) > 0 && frame.sunStrength > 0)
        {
            if (frame.sunShadows != 0)
            {
                TerrainHit blocker, unused;
                trace(query, surface.position + surface.normal * 1e-3, frame.sunDirection,
                    RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH, MASK_OPAQUE, 0, blocker, unused);
                sunVisibility = blocker.distance < MAX_DISTANCE ? 0 : 1;
            }
            else
            {
                sunVisibility = 1;
            }
        }
        float3 albedo = srgbToLinear(sampleTerrain(surface, hit.distance * frame.pixelSpread).rgb);
        color = albedo * illumination(surface, sunVisibility);
    }
    else if (frame.hasSky != 0)
    {
        color = skyColor(direction, frame.sunDirection) + sunDisc(direction, frame.sunDirection) * frame.sunStrength;
    }
    else
    {
        color = srgbToLinear(frame.fogColor);
    }

    if (translucentHit.distance < hit.distance)
    {
        Surface surface = translucentHit.surface();
        float4 texel = sampleTerrain(surface, translucentHit.distance * frame.pixelSpread);
        float3 albedo = srgbToLinear(texel.rgb);
        // No shadow ray of its own: in the sun wherever the sky reaches.
        float3 lit = albedo * illumination(surface, surface.skyLight);
        // What shines through takes on the surface's hue, not its darkness.
        float3 hue = albedo / max(max3(albedo.r, albedo.g, albedo.b), 1e-4);
        color = lerp(color * lerp(1, hue, texel.a), lit, texel.a);
    }

    colorOutput[pixel] = float4(linearToSrgb(filmic(color * frame.exposure)), 1);
    depthOutput[pixel] = depth;
}
