// Grades the bloom of a light in the player's hands as post_final_pass.slang does the picture. They are a layer over it
// (see hand_pass.slang), so that their glow stays with them where the picture is turned or generated.
import common.color;
import hand.hand_settings;
import post.grading;

[[vk::binding(1, 1)]] Sampler2D<float4> bloom;
// The light that the glow adds to what the display shows, linear. Smaller than the display, see HandLayerPass.
[[vk::binding(2, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> glowOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    glowOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float2 uv = (pixel + 0.5) / size;
    float3 shown = graded(bloom.SampleLevel(uv, 0).rgb * glowShare(), hand.saturation, hand.hueKeeping);
    if (hand.vignette != 0)
        shown = vignetted(shown, uv - 0.5);
    glowOutput[pixel] = srgbToLinear(shown);
}
