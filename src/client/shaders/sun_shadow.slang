// Traces one ray to the sun from each lit surface of the G-buffer.
import frame;
import terrain;
import tracing;

[[vk::binding(4)]] Texture2D<float4> albedoImage;
[[vk::binding(5)]] Texture2D<float4> normalRoughnessImage;
[[vk::binding(6)]] Texture2D<float> viewZImage;
[[vk::binding(7)]] Texture2D<float4> surfaceMetaImage;
[[vk::binding(8)]] [[vk::image_format("r8")]] RWTexture2D<float> sunShadowOutput;

static const float ORIGIN_BIAS = 1e-3;

// 1 in the sun, 0 in shadow. Whatever the camera doesn't see of the world still casts one.
float sunVisibility(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.sunStrength <= 0)
        return 0;

    if (dot(normalRoughnessImage[pixel].xyz, frame.sunDirection) <= 0)
        return 0;

    if (frame.sunShadows == 0)
        return 1;

    float3 position = reconstructPosition(cameraRay(pixel), viewZImage[pixel]);
    float3 geometricNormal = unpackNormal(surfaceMetaImage[pixel].rg);
    // Vertex normals and fixed ones may face the sun when the triangle doesn't.
    float side = dot(geometricNormal, frame.sunDirection) >= 0 ? 1 : -1;

    RayQuery<RAY_FLAG_NONE> query;
    SceneHit blocker, unused;
    trace(query, position + geometricNormal * side * ORIGIN_BIAS, frame.sunDirection,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH, MASK_OPAQUE | MASK_SHADOW_ONLY, 0, blocker, unused);
    return blocker.distance < MAX_DISTANCE ? 0 : 1;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    sunShadowOutput[pixel] = sunVisibility(pixel);
}
