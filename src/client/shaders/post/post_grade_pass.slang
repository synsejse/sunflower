// Mixes the bloom into the scene and maps it to the display with Complementary Shaders' color grading.
import common.color;
import common.frame;
import post.bloom.bloom_fog;
import post.bloom.bloom_upsample;
import post.post_scene;
import post.post_settings;

// Not valid without bloom.
[[vk::binding(4, 1)]] Sampler2D<float4> bloomTiles;
// With its brightness in the last component, for fxaa_pass.slang.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> gradedOutput;
// What eye_adaptation_pass.slang leaves, a power of 2. Not valid without PostSettings.eyeAdaptation.
[[vk::binding(6, 1)]] StructuredBuffer<float> adaptation;

static const float DARKNESS_BLOOM = 0.2;
// From 0 up to here, bright colors turn white.
static const float WHITE_LUMA = 16;
// From here down to 0, dark colors turn gray.
static const float GRAY_LUMA = 0.1;
static const float DARK_DESATURATION = 0.25;
// Complementary Shaders adds this to whatever saturation the player sets.
static const float EXTRA_SATURATION = 0.07;

float3 withBloom(uint2 pixel, float3 color)
{
    float share = post.bloomStrength + DARKNESS_BLOOM * frame.darkness;
    if (post.bloomFog != 0)
        share *= bloomFogShare(sceneDistance(pixel));
    return lerp(color, upsampledBloom(bloomTiles, pictureUv(pixel)), share);
}

float3 graded(float3 color)
{
    float brightness = luma(color);
    float3 shown = lerp(tonemap(color), 1, smoothstep(0, WHITE_LUMA, brightness));
    float darkness = 1 - smoothstep(0, GRAY_LUMA, brightness);
    shown = lerp(shown, luma(shown), darkness * DARK_DESATURATION);

    float saturation = post.saturation + EXTRA_SATURATION;
    float gray = saturation < 1 ? luma(shown) : (shown.r + shown.g + shown.b) / 3;
    return saturate(lerp(gray, shown, saturation));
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
    float3 shown = graded(color * exposure);
    gradedOutput[pixel] = float4(shown, luma(shown));
}
