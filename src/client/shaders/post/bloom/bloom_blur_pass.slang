// Blurs the levels of the bloom's pyramid into its tiles, all at once.
import common.frame;
import post.bloom.bloom_tiles;

[[vk::binding(0, 1)]] Sampler2D<float4> pyramid;
[[vk::binding(1, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> tilesOutput;

static const int RADIUS = 3;
// They add up to 64.
static const float WEIGHTS[2 * RADIUS + 1] = { 1, 6, 15, 20, 15, 6, 1 };

static const uint GROUP_SIDE = 8;
static const uint ROWS = GROUP_SIDE + 2 * RADIUS;
groupshared float3 rows[ROWS][GROUP_SIDE];

// On the axis of greater enlargement each step in the tile is exactly one blur tap. Share the
// perpendicular sums along it. This keeps fractional pyramid levels and non-square scaling.
[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 pixel : SV_DispatchThreadID, uint2 local : SV_GroupThreadID)
{
    uint2 size;
    tilesOutput.GetDimensions(size.x, size.y);
    float2 first = (pixel - local + 0.5) / referenceSize();
    float2 last = first + (GROUP_SIDE - 1) / referenceSize();
    float2 position = (pixel + 0.5) / referenceSize();
    float2 enlargement = frame.pictureSize / referenceSize();
    bool transpose = enlargement.x > enlargement.y;
    uint2 lane = transpose ? local.yx : local;
    float4 result = 0;

    // A group can straddle two tiles. The first covering tile owns the pixel.
    for (uint i = 0; i < BLOOM_TILE_COUNT; i++)
    {
        BloomTile tile = BLOOM_TILES[i];
        if (!tile.overlaps(first, last))
            continue;

        float level = tile.levelOf(frame.pictureSize);
        float2 texel = exp2(level + 1) / frame.pictureSize;
        float2 origin = (first - tile.offset) * tile.divisor;
        for (int row = lane.y; row < ROWS; row += GROUP_SIDE)
        {
            float3 sum = 0;
            for (int x = -RADIUS; x <= RADIUS; x++)
            {
                float2 step = float2(x, row - RADIUS);
                float2 base = float2(lane.x, 0) * tile.divisor;
                float2 uv = origin + (transpose ? base.yx : base) / referenceSize()
                    + (transpose ? step.yx : step) * texel;
                sum += pyramid.SampleLevel(uv, level).rgb * WEIGHTS[x + RADIUS];
            }
            rows[row][lane.x] = sum;
        }
        GroupMemoryBarrierWithGroupSync();

        if (result.a == 0 && tile.covers(position))
        {
            float3 sum = 0;
            for (uint y = 0; y <= 2 * RADIUS; y++)
                sum += rows[lane.y + y][lane.x] * WEIGHTS[y];
            result = float4(tile.encode(sum / (64 * 64)), 1);
        }
        GroupMemoryBarrierWithGroupSync();
    }
    if (all(pixel < size))
        tilesOutput[pixel] = result.rgb;
}
