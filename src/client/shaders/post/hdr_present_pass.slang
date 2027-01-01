// What an HDR display gets in place of vanilla's main target (see HdrOutput.java): the FP16 picture of the world
// under hands and overlays at paper white. The main target holds their combined coverage in alpha.
import common.color;

// Mirrored in DisplaySettings.java, 16 bytes.
struct DisplaySettings
{
    // Both in nits.
    float paperWhite;
    float peak;
    // Whether the main target got the backdrop of a picture this frame.
    uint hasPicture;
    // HDR10, which takes Rec. 2020 colors with the PQ curve. Otherwise scRGB: linear, 1 for 80 nits.
    uint isHdr10;
};

static const float SCRGB_WHITE_NITS = 80;
static const float PQ_MAX_NITS = 10000;

[[vk::push_constant]] ConstantBuffer<DisplaySettings> display;
[[vk::binding(0, 0)]] Texture2D<float4> mainTarget;
// Both stand in for nothing without a picture.
[[vk::binding(1, 0)]] Texture2D<float4> backdrop;
// Extended sRGB at display coordinates in the top left of the scratch image.
[[vk::binding(2, 0)]] Texture2D<float4> picture;
[[vk::binding(3, 0)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> presented;

// Linear Rec. 709 light in nits as HDR10 takes it: SMPTE ST 2084.
float3 hdr10(float3 nits)
{
    float3 rec2020 = mul(float3x3(0.627404, 0.329283, 0.043313,
                                  0.069097, 0.919540, 0.011363,
                                  0.016391, 0.088013, 0.895596), nits);
    float3 p = pow(rec2020 / PQ_MAX_NITS, 2610.0 / 16384);
    return pow((3424.0 / 4096 + (2413.0 / 128) * p) / (1 + (2392.0 / 128) * p), 2523.0 / 32);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    presented.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float4 composite = mainTarget[pixel];
    float3 shown = composite.rgb;
    if (display.hasPicture != 0)
    {
        // Vanilla blends in display space. Replace only the share of the SDR world left in that blend,
        // keeping additive hand glow and any translucent overlays exactly where they were drawn.
        float3 extra = picture[pixel].rgb - backdrop[pixel].rgb;
        shown = max(shown + (1 - composite.a) * extra, 0);
    }

    float3 nits = min(srgbToLinear(shown) * display.paperWhite, display.peak);
    presented[pixel] = float4(display.isHdr10 != 0 ? hdr10(nits) : nits / SCRGB_WHITE_NITS, 1);
}
