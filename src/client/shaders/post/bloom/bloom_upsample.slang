// Puts the bloom's tiles back together at the size of the screen.
module bloom_upsample;
import common.frame;
import post.bloom.bloom_tiles;

// Complementary Shaders' weight of each tile. The sum falls short of 1 on purpose.
public static const float TILE_SHARE = 0.155;
static const float DARKNESS_BLOOM = 0.2;

// How much of the picture the bloom takes the place of, for the strength that the player has set.
public float bloomShare(float strength)
{
    return strength + DARKNESS_BLOOM * frame.darkness;
}

// The bloom at a point of the screen, linear.
public float3 upsampledBloom(Sampler2D<float4> tiles, float2 uv)
{
    uint2 size;
    tiles.GetDimensions(size.x, size.y);

    float3 sum = 0;
    for (uint i = 0; i < BLOOM_TILE_COUNT; i++)
    {
        float2 position = BLOOM_TILES[i].offset + uv / BLOOM_TILES[i].divisor;
        sum += decodeBloom(tiles.SampleLevel(position * referenceSize() / size, 0).rgb);
    }
    return sum * TILE_SHARE;
}
