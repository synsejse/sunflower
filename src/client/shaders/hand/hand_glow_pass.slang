// The glow around a light in the player's hands: what bloom would make of their light if they were in the picture.
// They are a layer over it instead (see hand_pass.slang), so that their glow stays with them where the picture is
// turned or generated. Blurs the same sizes of their light as the bloom's tiles hold of the picture's, and adds them
// up as post_expose_pass.slang does.
import common.color;
import hand.hand_settings;
import post.bloom.bloom_tiles;
import post.bloom.bloom_upsample;
import post.grading;

// The hands' light: level n is the display halved n + 1 times.
[[vk::binding(1, 1)]] Sampler2D<float4> lightLevels;
// The light that the glow adds to what the display shows, linear. Smaller than the display, see HandLayerPass.
[[vk::binding(2, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> glowOutput;

// From a pixel to each of its four samples, in texels of the level. Every sample takes in four texels, which makes
// this about as wide as the blur of the bloom's tiles at a twelfth of its samples.
static const float REACH = 1;

float3 blurred(float2 uv, float level)
{
    float2 texel = exp2(level + 1) / float2(hand.displaySize);

    float3 sum = 0;
    for (uint i = 0; i < 4; i++)
    {
        float2 corner = float2(i & 1, i >> 1) * 2 - 1;
        sum += lightLevels.SampleLevel(uv + corner * REACH * texel, level).rgb;
    }
    return sum / 4;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    glowOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float2 uv = (pixel + 0.5) / size;
    float3 sum = 0;
    for (uint i = 0; i < BLOOM_TILE_COUNT; i++)
    {
        BloomTile tile = BLOOM_TILES[i];
        sum += blurred(uv, tile.levelOf(float2(hand.displaySize))) * tile.lightShare();
    }

    float3 shown = graded(sum * TILE_SHARE * glowShare(), hand.saturation, hand.hueKeeping);
    if (hand.vignette != 0)
        shown = vignetted(shown, uv - 0.5);
    glowOutput[pixel] = float4(srgbToLinear(shown), 1);
}
