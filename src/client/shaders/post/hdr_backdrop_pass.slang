// With an HDR display, the 8-bit picture that vanilla's main target gets while the display gets the FP16 one (see
// HdrOutput.java).
import post.hdr_vignette;

// HdrOutput.backdrop writes this one word.
struct Backdrop
{
    // Vanilla's vignette, see hdr_vignette.slang.
    uint vignetteTint;
};

[[vk::push_constant]] ConstantBuffer<Backdrop> settings;
// Extended sRGB, at least as large as the backdrop and with the same center.
[[vk::binding(0, 0)]] Texture2D<float4> picture;
[[vk::binding(1, 0)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> backdrop;
[[vk::binding(2, 0)]] Sampler2D<float4> vignetteMask;

// hdr_present_pass.slang takes every pixel of the main target that still equals the backdrop for the world. White text
// and the crosshair must not, so the backdrop stops short of white.
static const float BRIGHTEST_BACKDROP = 0.98;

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
    backdrop[pixel] = float4(min(color, BRIGHTEST_BACKDROP), 1);
}
