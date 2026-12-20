// Only the HDR compositor, brightness view and selection outline need a separate backdrop.
import common.color;
import post.display_mapping;
import post.grading;
import post.hdr_vignette;

[[vk::push_constant]] ConstantBuffer<OutputSettings> settings;
// Exposed HDR in gamma space. The warp has already cropped the margin if it turned the picture.
[[vk::binding(0, 0)]] Sampler2D<float4> picture;
[[vk::binding(1, 0)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> backdrop;
[[vk::binding(2, 0)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> hdrPicture;
[[vk::binding(3, 0)]] Sampler2D<float4> vignetteMask;

// hdr_present_pass.slang takes every pixel of the main target that still equals the backdrop for the world. White text
// and the crosshair must not, so the backdrop stops short of white.
static const float BRIGHTEST_BACKDROP = 0.98;

// Gray up to paper white, then from blue through cyan, green and yellow to red at the peak, in equal steps of nits.
float3 brightnessColor(float3 color)
{
    // Each channel stops at the peak, as in hdr_present_pass.slang.
    float brightness = luminance(min(srgbToLinear(color), settings.headroom));
    if (brightness <= 1 || settings.headroom <= 1)
        return linearToSrgb(float3(brightness));

    float t = 4 * saturate((brightness - 1) / (settings.headroom - 1));
    return saturate(float3(t - 2, 2 - abs(t - 2), 2 - t));
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    backdrop.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float3 color = displayColor(picture, settings, pixel, size);
    if (settings.headroom == 0)
    {
        backdrop[pixel] = float4(color + dither(pixel, settings.ditherFrame), 1);
        return;
    }

    color *= vignetteFactor(vignetteMask, settings.borderTint, pixel, size);
    if (settings.showsBrightness != 0)
    {
        backdrop[pixel] = float4(brightnessColor(color), 1);
        return;
    }

    hdrPicture[pixel] = float4(color, 1);
    backdrop[pixel] = float4(min(color, BRIGHTEST_BACKDROP), 1);
}
