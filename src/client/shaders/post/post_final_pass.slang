// The last touches to the graded picture: sharpening, vignette and dither.
import common.color;
import common.frame;
import post.grading;
import post.post_settings;

[[vk::binding(1, 1)]] Sampler2D<float4> gradedImage;
// RGBA8, or FP16 for an HDR display (see frame.headroom), which is why the shader names no format.
[[vk::binding(2, 1)]] [[vk::image_format("unknown")]] RWTexture2D<float4> displayOutput;

float3 sharpened(float2 uv)
{
    float3 color = gradedImage.SampleLevel(uv, 0).rgb;
    if (post.sharpening <= 0)
        return color;

    // The same part of the screen's height as of its width, so less than a pixel up and down. Complementary Shaders
    // does so, and its strength is tuned to it.
    float step = 1.0 / frame.pictureSize.x;
    float3 neighbours = gradedImage.SampleLevel(uv + float2(step, 0), 0).rgb
        + gradedImage.SampleLevel(uv - float2(step, 0), 0).rgb
        + gradedImage.SampleLevel(uv + float2(0, step), 0).rgb
        + gradedImage.SampleLevel(uv - float2(0, step), 0).rgb;
    return color * (1 + 0.05 * post.sharpening) - neighbours * 0.0125 * post.sharpening;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.pictureSize))
        return;

    float2 uv = pictureUv(pixel);
    float3 color = sharpened(uv);
    if (post.vignette != 0)
        color = vignetted(color, (uv - 0.5) * post.overscan);
    // FP16 has steps fine enough without it.
    if (frame.headroom == 0)
        color += dither(pixel);
    displayOutput[pixel] = float4(max(color, 0), 1);
}
