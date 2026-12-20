// Mixes the bloom into the scene and maps it to the display with Complementary Shaders' color grading.
import common.color;
import common.frame;
import post.bloom.bloom_fog;
import post.bloom.bloom_upsample;
import post.grading;
import post.post_scene;
import post.post_settings;

// Not valid without bloom.
[[vk::binding(4, 1)]] Sampler2D<float4> bloomTiles;
// With its brightness in the last component, for fxaa_pass.slang.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> gradedOutput;
// What eye_adaptation_pass.slang leaves, a power of 2. Not valid without PostSettings.eyeAdaptation.
[[vk::binding(6, 1)]] StructuredBuffer<float> adaptation;

float3 withBloom(uint2 pixel, float3 color)
{
    float share = bloomShare(post.bloomStrength);
    if (post.bloomFog != 0)
        share *= bloomFogShare(sceneDistance(pixel));
    return lerp(color, upsampledBloom(bloomTiles, pictureUv(pixel)), share);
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
    float3 shown = graded(color * exposure, post.saturation, post.hueKeeping, frame.headroom);
    gradedOutput[pixel] = float4(shown, luma(shown));
}
