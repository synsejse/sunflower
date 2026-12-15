// Traces the camera ray and writes what it hits into the G-buffer. FrameTargets describes each image.
import color;
import frame;
import hit_material;
import ipbr;
import lighting;
import lights;
import material_response;
import terrain;
import tracing;
import wet_puddles;

[[vk::binding(0, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> albedoOutput;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalRoughnessOutput;
[[vk::binding(2, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> viewZOutput;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionVectorOutput;
[[vk::binding(4, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> surfaceMetaOutput;
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> translucentAddOutput;
[[vk::binding(6, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> translucentMulOutput;
[[vk::binding(7, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;
// --- Milestone #4 ---
[[vk::binding(8, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> emissionOutput;
[[vk::binding(9, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> materialOutput;
// ---

// A previous UV outside of the image, for what was behind the camera: projecting it would mirror it into view.
static const float2 OFFSCREEN_UV = -1;

float2 screenMotion(float4 prevClip, uint2 pixel)
{
    float2 prevUv = prevClip.w > 1e-6 ? prevClip.xy / prevClip.w * 0.5 + 0.5 : OFFSCREEN_UV;
    return prevUv - pixelUv(pixel);
}

void writeSurface(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, float3 direction)
{
    Surface surface = hit.surface(direction);
    // --- Milestone #4 ---
    float footprint = hit.distance * frame.pixelSpread;
    IpbrMaterial material = materialOf(hit, surface, direction, footprint);
    material.evaluate();
    float glow = hit.hasFlag(FLAG_DYNAMIC)
        ? 0
        : blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
    emissionOutput[pixel] = emittedRadiance(material, glow);

    float3 normal = surface.normal;
    if (!hit.hasFlag(FLAG_DYNAMIC))
    {
        addRelief(surface, footprint, material, normal);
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
        geometryRecords[hit.record], hit.triangle, hit.barycentrics, surface.position, frame.cameraDelta);
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(prevPosition, 1)), pixel);
    motionVectorOutput[pixel] = float4(motion, prevViewDepth(prevPosition) - viewZ, hit.hasFlag(FLAG_DYNAMIC) ? 1 : 0);
}

void writeSky(uint2 pixel, float3 direction)
{
    albedoOutput[pixel] = float4(0, 0, 0, KIND_SKY);
    normalRoughnessOutput[pixel] = 0;
    surfaceMetaOutput[pixel] = 0;
    emissionOutput[pixel] = 0;
    materialOutput[pixel] = 0;
    viewZOutput[pixel] = SKY_VIEW_Z;
    depthOutput[pixel] = 0;

    // Infinitely far away, so that only turning the camera moves it.
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(direction, 0)), pixel);
    motionVectorOutput[pixel] = float4(motion, 0, 0);
}

// The composite pass computes `color * translucentMul + translucentAdd`.
void writeTranslucent(uint2 pixel, SceneHit hit, float3 direction)
{
    Surface surface = hit.surface(direction);
    // --- Milestone #4 ---
    IpbrMaterial material = materialOf(hit, surface, direction, hit.distance * frame.pixelSpread);
    material.evaluateTranslucent();
    float3 albedo = srgbToLinear(material.color);
    float alpha = material.alpha;
    // ---
    // No shadow ray of its own: in the sun wherever the sky reaches.
    float3 lit = hit.hasFlag(FLAG_UNLIT)
        ? albedo
        : albedo * illumination(surface.normal, surface.skyLight, surface.blockLight, surface.skyLight)
            + emittedRadiance(material, 0);
    // What shines through takes on the surface's hue, not its darkness.
    float3 hue = albedo / max(max3(albedo.r, albedo.g, albedo.b), 1e-4);
    float3 transmission = hit.hasFlag(FLAG_ADDITIVE) ? 1 : lerp(1, hue, alpha) * (1 - alpha);

    translucentAddOutput[pixel] = float4(lit * alpha, hit.distance);
    translucentMulOutput[pixel] = float4(transmission, 1);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float3 direction = cameraRay(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit, translucentHit;
    trace(query, frame.eye, direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_TRANSLUCENT, frame.pixelSpread,
        hit, translucentHit);

    if (hit.distance < MAX_DISTANCE)
        writeSurface(query, pixel, hit, direction);
    else
        writeSky(pixel, direction);

    if (translucentHit.distance < hit.distance)
    {
        writeTranslucent(pixel, translucentHit, direction);
        return;
    }

    translucentAddOutput[pixel] = 0;
    translucentMulOutput[pixel] = 1;
}
