// Traces the camera ray and writes what it hits into the G-buffer. FrameTargets describes each image.
import anisotropic;
import color;
import distant_light_bokeh;
import foliage;
import frame;
import hit_material;
import ipbr;
import lighting;
import lights;
import material_response;
import terrain;
import tracing;
// --- Milestone #9 ---
import entity_effects;
import portals;
// --- End of Milestone #9 ---
import water_glass;
import wet_puddles;

[[vk::binding(0, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> albedoOutput;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalRoughnessOutput;
[[vk::binding(2, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> viewZOutput;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionVectorOutput;
[[vk::binding(4, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> surfaceMetaOutput;
[[vk::binding(5, 1)]] [[vk::image_format("rgba32f")]] RWTexture2D<float4> refractionOutput;
[[vk::binding(6, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;
// --- Milestone #4 ---
[[vk::binding(7, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> emissionOutput;
[[vk::binding(8, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> materialOutput;
// ---
// Milestone #7: only for foliage.
[[vk::binding(9, 1)]] [[vk::image_format("rgb10_a2")]] RWTexture2D<float4> foliageSunOffsetOutput;

// A previous UV outside of the image, for what was behind the camera: projecting it would mirror it into view.
static const float2 OFFSCREEN_UV = -1;
// As large as ORIGIN_BIAS in surface.slang.
static const float SUN_ORIGIN_BIAS = 1e-3;

float2 clipUv(float4 clip)
{
    return clip.w > 1e-6 ? clip.xy / clip.w * 0.5 + 0.5 : OFFSCREEN_UV;
}

// --- Milestone #3 ---
// Waves show a surface in other pixels than its own, and move on by the next frame. The motion is that of the surface.
float2 screenMotion(float4 prevClip, float4 clip, uint2 pixel, float waterDistance)
{
    bool isBent = waterDistance > 0 || frame.cameraMedium == MEDIUM_WATER;
    return clipUv(prevClip) - (isBent ? clipUv(clip) : pixelUv(pixel));
}

// `waterDistance` is how far away the water is whose waves have turned the camera ray into `direction`, or 0.
void writeSurface(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, float3 direction,
                  RayFootprint footprint, float waterDistance)
{
    // --- Milestone #7 ---
    Surface surface = foliageSurface(hit.surface(direction));
    if (surface.foliage != FOLIAGE_NONE)
    {
        foliageSunOffsetOutput[pixel] =
            packSunOffset(foliageSunOrigin(hit, surface, SUN_ORIGIN_BIAS) - surface.position);
    }
    // --- Milestone #4 + #7 + #9 + #10 ---
    float spreadFootprint = hit.distance * frame.pixelSpread;
    IpbrMaterial material = materialOf(hit, surface, direction, footprint);
    material.evaluate();
    material.color *= foliageTint(surface);
    material.color = withEntityEffects(surface, material.color);
    float glow = hit.hasFlag(FLAG_DYNAMIC)
        ? selfLitGlow(surface) // --- Milestone #9 ---
        : blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
    // --- Milestone #5 ---
    if (glow > 0 || material.emission > 0)
        material.color = distantLightAlbedo(material.color, surface.position, surface.geometricNormal, hit.distance);
    emissionOutput[pixel] = emittedRadiance(material, glow);

    float3 normal = surface.normal;
    if (!hit.hasFlag(FLAG_DYNAMIC))
    {
        addRelief(surface, spreadFootprint, material, normal);
        addPuddle(query, surface, material, normal);
    }
    materialOutput[pixel] = MaterialResponse(material.highlightSmoothness, material.smoothness, material.fresnel,
        material.highlightStrength).packed();
    // Without materials, only puddles are smooth.
    float roughness = frame.hasMaterials(MATERIALS_INTEGRATED_PBR)
        ? reflectionRoughness(material.smoothness)
        : frame.defaultRoughness * (1 - material.smoothness);
    albedoOutput[pixel] = float4(material.color, hit.hasFlag(FLAG_UNLIT) ? KIND_UNLIT : KIND_LIT);
    normalRoughnessOutput[pixel] = float4(normal, roughness);
    // ---
    surfaceMetaOutput[pixel] = float4(packNormal(surface.geometricNormal), surface.skyLight, surface.blockLight);

    float viewZ = viewDepth(surface.position);
    float4 clip = mul(frame.worldToClip, float4(surface.position, 1));
    viewZOutput[pixel] = viewZ;
    depthOutput[pixel] = clip.z / clip.w;

    float3 prevPosition = loadPrevPosition(
        geometryRecords[hit.record], hit.triangle, hit.barycentrics, surface.position, frame.cameraDelta,
        frame.prevWind);
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(prevPosition, 1)), clip, pixel, waterDistance);
    motionVectorOutput[pixel] = float4(motion, prevViewDepth(prevPosition) - viewZ,
        hit.hasFlag(FLAG_DYNAMIC) ? 1 : encodeFoliage(surface.foliage));

    refractionOutput[pixel] = waterDistance > 0
        ? float4(surface.position - reconstructPosition(cameraRay(pixel), viewZ), waterDistance)
        : 0;
}

void writeSky(uint2 pixel, float3 direction, float waterDistance)
{
    albedoOutput[pixel] = float4(0, 0, 0, KIND_SKY);
    normalRoughnessOutput[pixel] = 0;
    surfaceMetaOutput[pixel] = 0;
    emissionOutput[pixel] = 0;
    materialOutput[pixel] = 0;
    viewZOutput[pixel] = SKY_VIEW_Z;
    depthOutput[pixel] = 0;

    // Infinitely far away, so that only turning the camera moves it.
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(direction, 0)),
        mul(frame.worldToClip, float4(direction, 0)), pixel, waterDistance);
    motionVectorOutput[pixel] = float4(motion, 0, 0);

    refractionOutput[pixel] = waterDistance > 0 ? float4(direction - cameraRay(pixel), waterDistance) : 0;
}

// --- Milestone #9 ---
// End portals glow brightly in HDR via emissionOutput so translucent surfaces in front of them still work cleanly.
void writeEndPortal(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, float3 direction)
{
    float3 light = shadeEndPortal(query, pixel, hit, hit.surface(direction));
    albedoOutput[pixel] = float4(0, 0, 0, KIND_LIT);
    emissionOutput[pixel] = light;
    materialOutput[pixel] = 0;
}
// --- End of Milestone #9 ---

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float3 direction = cameraRay(pixel);
    RayFootprint footprint = cameraFootprint(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit, water;
    trace(query, frame.eye, direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_TRANSLUCENT, footprint, hit, water);

    // --- Milestone #3 ---
    // Waves turn the ray, so it has to look again for what is behind them.
    float waterDistance = 0;
    if (frame.waterWaves != 0 && water.distance < hit.distance)
    {
        waterDistance = max(water.distance, 1e-3);
        float3 origin = frame.eye + direction * waterDistance;
        direction = refractedDirection(water.surface(direction), direction, waterDistance);
        footprint = RayFootprint.cone(frame.pixelSpread);
        trace(query, origin, direction, RAY_FLAG_NONE, MASK_OPAQUE, footprint, hit, water);
        if (hit.distance < MAX_DISTANCE)
            hit.distance = min(hit.distance + waterDistance, MAX_DISTANCE - 1);
    }

    if (hit.distance < MAX_DISTANCE)
    {
        writeSurface(query, pixel, hit, direction, footprint, waterDistance);
        // --- Milestone #9 ---
        if (isEndPortal(hit))
            writeEndPortal(query, pixel, hit, direction);
        // --- End of Milestone #9 ---
    }
    else
    {
        writeSky(pixel, direction, waterDistance);
    }
}
