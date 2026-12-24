// Mix bloom into linear light and expose it. Filter in gamma space without a ceiling on highlights.
import common.color;
import common.frame;
import post.bloom.bloom_fog;
import post.post_scene;
import post.post_settings;

// Not valid without bloom.
[[vk::binding(6, 1)]] Sampler2D<float4> bloom;
// With its brightness in the last component, for fxaa_pass.slang.
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> exposedOutput;
// What eye_adaptation_pass.slang leaves, a power of 2. Not valid without PostSettings.eyeAdaptation.
[[vk::binding(8, 1)]] StructuredBuffer<float> adaptation;

float fogShare(SceneDistances distances)
{
    return lerp(bloomFogShare(distances.layer), bloomFogShare(distances.surface), distances.surfaceShare);
}

float3 withBloom(uint2 pixel, float3 color)
{
    float2 uv = pictureUv(pixel);
    float share = bloomShare(post.bloomStrength);
    // It is the same at all distances elsewhere.
    if (post.bloomFog != 0 && frame.dimension == Dimension::Nether)
    {
        EdgeDistances distances = EdgeDistances(uv, color);
        share *= lerp(fogShare(distances.near), fogShare(distances.far), distances.farShare);
    }
    return lerp(color, bloom.SampleLevel(uv, 0).rgb, share);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.pictureSize))
        return;

    float3 color = sceneColor(pixel);
    if (post.bloom != 0)
        color = withBloom(pixel, color);
    float exposure = frame.exposure;
    if (post.eyeAdaptation > 0)
        exposure *= exp2(adaptation[0]);
    float3 exposed = linearToGamma(storableLight(color * exposure));
    exposedOutput[pixel] = float4(exposed, luma(exposed));
}
