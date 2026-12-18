// The last touches to the graded picture: sharpening, vignette and dither.
import common.color;
import common.frame;
import common.noise;
import post.post_settings;

[[vk::binding(1, 1)]] Sampler2D<float4> gradedImage;
[[vk::binding(2, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> displayOutput;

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

// The gradients of sky and fog are finer than 8 bits can show. Noise of up to one step either way hides the edges
// between steps.
float dither(uint2 pixel)
{
    float2 noise = spatiotemporalNoise(pixel, frame.frameIndex);
    return (noise.x + noise.y - 1) / 255;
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
    {
        float2 fromCenter = (uv - 0.5) * post.overscan;
        // Bright colors stay as they are.
        color *= 1 - dot(fromCenter, fromCenter) * (1 - luma(color));
    }
    displayOutput[pixel] = float4(color + dither(pixel), 1);
}
