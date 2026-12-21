// Blurs the levels of the bloom's pyramid into its tiles, all at once.
import common.frame;
import post.bloom.bloom_tiles;

[[vk::binding(0, 1)]] Sampler2D<float4> pyramid;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> tilesOutput;

static const int RADIUS = 3;
// They add up to 64.
static const float WEIGHTS[2 * RADIUS + 1] = { 1, 6, 15, 20, 15, 6, 1 };

float3 blurred(BloomTile tile, float2 position)
{
    float level = tile.levelOf(frame.pictureSize);
    // Level zero is half the picture. Above the reference size a tile samples a coarser level.
    float2 texel = exp2(level + 1) / frame.pictureSize;
    float2 center = (position - tile.offset) * tile.divisor;

    float3 sum = 0;
    for (int y = -RADIUS; y <= RADIUS; y++)
    {
        for (int x = -RADIUS; x <= RADIUS; x++)
        {
            float2 uv = center + float2(x, y) * texel;
            sum += pyramid.SampleLevel(uv, level).rgb * WEIGHTS[x + RADIUS] * WEIGHTS[y + RADIUS];
        }
    }
    return sum / (64 * 64);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    tilesOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float2 position = (pixel + 0.5) / referenceSize();
    for (uint i = 0; i < BLOOM_TILE_COUNT; i++)
    {
        BloomTile tile = BLOOM_TILES[i];
        if (!tile.covers(position))
            continue;

        tilesOutput[pixel] = float4(tile.encode(blurred(tile, position)), 1);
        return;
    }
    tilesOutput[pixel] = 0;
}
