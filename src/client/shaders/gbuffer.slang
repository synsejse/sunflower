// Traces the camera ray and writes what it hits into the G-buffer. FrameTargets describes each image.
import frame;
import lighting;
import lights;
import terrain;
import tracing;
import water_glass;

[[vk::binding(0, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> albedoOutput;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalRoughnessOutput;
[[vk::binding(2, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> viewZOutput;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionVectorOutput;
[[vk::binding(4, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> surfaceMetaOutput;
[[vk::binding(5, 1)]] [[vk::image_format("rgba32f")]] RWTexture2D<float4> refractionOutput;
[[vk::binding(6, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;

// A previous UV outside of the image, for what was behind the camera: projecting it would mirror it into view.
static const float2 OFFSCREEN_UV = -1;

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
void writeSurface(uint2 pixel, SceneHit hit, float3 direction, float waterDistance)
{
    Surface surface = hit.surface(direction);
    float3 albedo = sampleSurface(hit, surface, hit.distance * frame.pixelSpread).rgb;
    float glow = hit.hasFlag(FLAG_DYNAMIC)
        ? 0
        : blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
    albedoOutput[pixel] = float4(albedo, hit.hasFlag(FLAG_UNLIT) ? KIND_UNLIT : litKind(glow));
    normalRoughnessOutput[pixel] = float4(surface.normal, frame.defaultRoughness);
    surfaceMetaOutput[pixel] = float4(packNormal(surface.geometricNormal), surface.skyLight, surface.blockLight);

    float viewZ = viewDepth(surface.position);
    float4 clip = mul(frame.worldToClip, float4(surface.position, 1));
    viewZOutput[pixel] = viewZ;
    depthOutput[pixel] = clip.z / clip.w;

    float3 prevPosition = loadPrevPosition(
        geometryRecords[hit.record], hit.triangle, hit.barycentrics, surface.position, frame.cameraDelta);
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(prevPosition, 1)), clip, pixel, waterDistance);
    motionVectorOutput[pixel] = float4(motion, prevViewDepth(prevPosition) - viewZ, hit.hasFlag(FLAG_DYNAMIC) ? 1 : 0);

    refractionOutput[pixel] = waterDistance > 0
        ? float4(surface.position - reconstructPosition(cameraRay(pixel), viewZ), waterDistance)
        : 0;
}

void writeSky(uint2 pixel, float3 direction, float waterDistance)
{
    albedoOutput[pixel] = float4(0, 0, 0, KIND_SKY);
    normalRoughnessOutput[pixel] = 0;
    surfaceMetaOutput[pixel] = 0;
    viewZOutput[pixel] = SKY_VIEW_Z;
    depthOutput[pixel] = 0;

    // Infinitely far away, so that only turning the camera moves it.
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(direction, 0)),
        mul(frame.worldToClip, float4(direction, 0)), pixel, waterDistance);
    motionVectorOutput[pixel] = float4(motion, 0, 0);

    refractionOutput[pixel] = waterDistance > 0 ? float4(direction - cameraRay(pixel), waterDistance) : 0;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float3 direction = cameraRay(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit, water;
    trace(query, frame.eye, direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_TRANSLUCENT, frame.pixelSpread, hit, water);

    // --- Milestone #3 ---
    // Waves turn the ray, so it has to look again for what is behind them.
    float waterDistance = 0;
    if (frame.waterWaves != 0 && water.distance < hit.distance)
    {
        waterDistance = max(water.distance, 1e-3);
        float3 origin = frame.eye + direction * waterDistance;
        direction = refractedDirection(water.surface(direction), direction, waterDistance);
        trace(query, origin, direction, RAY_FLAG_NONE, MASK_OPAQUE, frame.pixelSpread, hit, water);
        if (hit.distance < MAX_DISTANCE)
            hit.distance = min(hit.distance + waterDistance, MAX_DISTANCE - 1);
    }

    if (hit.distance < MAX_DISTANCE)
        writeSurface(pixel, hit, direction, waterDistance);
    else
        writeSky(pixel, direction, waterDistance);
}
