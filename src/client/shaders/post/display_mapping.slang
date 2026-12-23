// Display mapping shared by the final draw and the backdrop that HDR and the selection outline keep.
module display_mapping;

import common.color;
import post.grading;

// First 40 bytes of both passes, written by HdrOutput.
public struct OutputSettings
{
    // Peak brightness divided by paper white, or 0 for SDR.
    public float headroom;
    public uint showsBrightness;
    public uint borderTint;
    public uint ditherFrame;
    public float saturation;
    public float hueKeeping;
    public float sharpening;
    // The rest of PictureLook.java. Its exposure is in frame.exposure.
    public float vignette;
    public float contrast;
    public float warmth;
};

// Sharpening adapted from Complementary Shaders. A neighbour can be many times brighter than white before
// tone mapping, so keep its dark fringe within the detail of this pixel.
float3 sharpened(Sampler2D<float4> picture, OutputSettings settings, float3 color, float2 uv, float step)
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

public float3 displayColor(Sampler2D<float4> picture, OutputSettings settings, uint2 pixel, uint2 size)
{
    uint2 pictureSize;
    picture.GetDimensions(pictureSize.x, pictureSize.y);
    uint2 source = pixel + (pictureSize - size) / 2;
    float2 uv = (source + 0.5) / pictureSize;
    float4 exposed = picture.SampleLevel(uv, 0);
    float3 light = gammaToLinear(sharpened(picture, settings, exposed.rgb, uv, 1.0 / pictureSize.x));
    light = withContrast(withWarmth(light, settings.warmth), settings.contrast);
    float3 color = graded(light, settings.saturation, settings.hueKeeping, settings.headroom);
    color = lerp(color, vignetted(color, (pixel + 0.5) / size - 0.5), settings.vignette);

    // frame_warp_pass.slang leaves the weight from the previous picture in negative alpha for the edge view.
    if (exposed.a < 0)
    {
        float3 tint = lerp(float3(1, 0, 1), float3(0, 1, 1), saturate(-exposed.a - 1));
        color = exposed.a < -2 ? 1 : lerp(color, tint, 0.45);
    }
    return color;
}
