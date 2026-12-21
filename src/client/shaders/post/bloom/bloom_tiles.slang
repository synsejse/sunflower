// The image that holds the bloom in six sizes side by side, from sharp to wide, as Complementary Shaders lays it out.
// Positions are in parts of referenceSize.
module bloom_tiles;
import common.frame;

// Larger screens don't get larger tiles. PostProcessPass mirrors it, and the part of it that the tiles cover.
static const float2 MAX_REFERENCE_SIZE = float2(1920, 1080);
// Around each tile, so that the next one doesn't show at its edge.
static const float PADDING = 0.005;
// The brightest bloom there can be, linear.
static const float MAX_BLOOM = 128;

public struct BloomTile
{
    public float2 offset;
    // How much smaller than the screen it is. BloomPyramid.LAST_TILE_LOD is that of the last one.
    public float divisor;
    // Scales the encoded color.
    public float weight;

    public bool overlaps(float2 first, float2 last)
    {
        return all(last > offset - PADDING) && all(first < offset + 1 / divisor + PADDING);
    }

    public bool covers(float2 position)
    {
        return overlaps(position, position);
    }

    // Everything is hazy in the Nether.
    float strength()
    {
        return frame.dimension == Dimension::Nether ? 1 : weight;
    }

    // The fourth root spreads dark colors over more of what the tiles can hold. They are also interpolated like this.
    public float3 encode(float3 color)
    {
        return saturate(pow(color / MAX_BLOOM, 0.25) * strength());
    }

    // What scaling the encoded color leaves of the light itself.
    public float lightShare()
    {
        float squared = strength() * strength();
        return squared * squared;
    }

    // The level it is blurred from in a pyramid whose first level is half of a picture of this size.
    public float levelOf(float2 pictureSize)
    {
        float2 enlargement = pictureSize / min(pictureSize, MAX_REFERENCE_SIZE);
        return log2(divisor * max(enlargement.x, enlargement.y)) - 1;
    }
};

public static const uint BLOOM_TILE_COUNT = 6;
public static const BloomTile BLOOM_TILES[BLOOM_TILE_COUNT] = {
    { float2(0.0, 0.0), 4, 1.0 },
    { float2(0.0, 0.26), 8, 1.0 },
    { float2(0.135, 0.26), 16, 1.0 },
    { float2(0.2075, 0.26), 32, 0.8 },
    { float2(0.135, 0.3325), 64, 0.8 },
    { float2(0.160625, 0.3325), 128, 0.6 },
};

public float2 referenceSize()
{
    return min(float2(frame.pictureSize), MAX_REFERENCE_SIZE);
}

public float3 decodeBloom(float3 encoded)
{
    float3 squares = encoded * encoded;
    return squares * squares * MAX_BLOOM;
}
