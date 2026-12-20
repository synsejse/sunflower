// Vanilla's vignette for a picture that goes to an HDR display, which vanilla can't draw itself (see HdrOutput.java).
module hdr_vignette;

// What to multiply a color of the display with, as vanilla's blend does (ONE_MINUS_SRC_COLOR). `tint` is the ARGB
// that Hud.extractVignette draws the texture with, which is red at the world border, and 0 for no vignette. The
// texture covers the screen, so this comes after the frame warp and after cropping the picture to the display.
public float3 vignetteFactor(Sampler2D<float4> mask, uint tint, uint2 pixel, uint2 size)
{
    if (tint == 0)
        return 1;

    float2 uv = (pixel + 0.5) / size;
    float3 color = float3((tint >> 16) & 255, (tint >> 8) & 255, tint & 255) / 255;
    // Row 0 of the main target is the bottom of the screen.
    return 1 - mask.SampleLevel(float2(uv.x, 1 - uv.y), 0).rgb * color;
}
