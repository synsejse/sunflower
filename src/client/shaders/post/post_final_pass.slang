// Only here does the exposed, turned picture meet the display. HdrOutput.backdrop writes these eight words.
import common.color;
import post.grading;
import post.hdr_vignette;

struct OutputSettings
{
    // Peak brightness divided by paper white, or 0 for SDR.
    float headroom;
    uint showsBrightness;
    uint borderTint;
    uint ditherFrame;
    float saturation;
    float hueKeeping;
    float sharpening;
    uint vignette;
};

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

// Complementary Shaders uses the same step horizontally and vertically. A bright neighbour can be many
// times brighter than white before tone mapping, so keep its dark fringe within the detail of this pixel.
float3 sharpened(float3 color, float2 uv, float step)
{
    if (settings.sharpening <= 0)
        return color;

    float3 neighbours = picture.SampleLevel(uv + float2(step, 0), 0).rgb
        + picture.SampleLevel(uv - float2(step, 0), 0).rgb
        + picture.SampleLevel(uv + float2(0, step), 0).rgb
        + picture.SampleLevel(uv - float2(0, step), 0).rgb;
    float3 detail = color - neighbours * 0.25;
    return color + max(detail, -color) * (0.05 * settings.sharpening);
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
    uint2 source = pixel + (pictureSize - size) / 2;
    float2 uv = (source + 0.5) / pictureSize;
    float4 exposed = picture.SampleLevel(uv, 0);
    float3 light = gammaToLinear(sharpened(exposed.rgb, uv, 1.0 / pictureSize.x));
    float3 color = graded(light, settings.saturation, settings.hueKeeping, settings.headroom);
    if (settings.vignette != 0)
        color = vignetted(color, (pixel + 0.5) / size - 0.5);

    // frame_warp_pass.slang leaves the weight from the previous picture in negative alpha for the edge view.
    if (exposed.a < 0)
    {
        float3 tint = lerp(float3(1, 0, 1), float3(0, 1, 1), saturate(-exposed.a - 1));
        color = exposed.a < -2 ? 1 : lerp(color, tint, 0.45);
    }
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
