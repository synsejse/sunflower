// With an HDR display, the 8-bit picture that vanilla's main target gets while the display gets the FP16 one (see
// HdrOutput.java). As the debug view HDR_BRIGHTNESS, how bright the display shows each pixel instead.
import common.color;
import post.hdr_vignette;

// HdrOutput.backdrop writes these three words.
struct Backdrop
{
    // Vanilla's vignette, see hdr_vignette.slang.
    uint vignetteTint;
    // Peak brightness divided by paper white.
    float headroom;
    uint showsBrightness;
};

[[vk::push_constant]] ConstantBuffer<Backdrop> settings;
// Extended sRGB, at least as large as the backdrop and with the same center.
[[vk::binding(0, 0)]] Texture2D<float4> picture;
[[vk::binding(1, 0)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> backdrop;
[[vk::binding(2, 0)]] Sampler2D<float4> vignetteMask;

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
    uint2 size, pictureSize;
    backdrop.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    picture.GetDimensions(pictureSize.x, pictureSize.y);
    float3 color = picture[pixel + (pictureSize - size) / 2].rgb;
    color *= vignetteFactor(vignetteMask, settings.vignetteTint, pixel, size);
    if (settings.showsBrightness != 0)
        backdrop[pixel] = float4(brightnessColor(color), 1);
    else
        backdrop[pixel] = float4(min(color, BRIGHTEST_BACKDROP), 1);
}
