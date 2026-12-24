// Draws the light that waves bundle below the surface of water: a grid lies on the water, and each of its corners goes
// to where the light lands that falls on it there. The closer that brings them, the brighter it is, and where the grid
// folds over itself the light of all its layers adds up. It covers the piece of water after which the waves repeat,
// once for each depth (see waves.slang).
import common.frame;
import translucency.waves;

[[vk::binding(1)]] Sampler2D<float4> waveImage;

// Of the grid, in one tile.
static const uint CELLS = 128;
// More of them on each side, whose light comes in from the waves next to the tile. Caustics.java draws as many.
static const uint MARGIN = 12;
static const uint ROW_CELLS = CELLS + 2 * MARGIN;
// A single texel of the brightest folds would flicker.
static const float MAX_LIGHT = 12;

struct Corner
{
    float4 position : SV_Position;
    // Both in tiles.
    float2 surface : SURFACE;
    float2 landed : LANDED;
};

// Of the waves that are narrow enough to bundle light, as in waveNormal.
float2 waveSlope(float2 position)
{
    float2 wind = waveWind() * WAVES_PER_POSITION;
    return WAVE_SLOPE * (WAVES_SHARE * (waveImage.SampleLevel(position + wind, 0).rg - 0.5)
        + RIPPLES_SHARE * (waveImage.SampleLevel(position * 4 - 2 * wind, 0).rg - 0.5));
}

// A strip of triangles for each row of the grid, and all rows for each tile.
[shader("vertex")]
Corner vertexMain(uint vertex : SV_VulkanVertexID, uint instance : SV_VulkanInstanceID)
{
    uint tile = instance / ROW_CELLS;
    uint2 corner = uint2(vertex / 2, instance % ROW_CELLS + vertex % 2);
    Corner result;
    result.surface = (float2(corner) - MARGIN) / CELLS;
    float depth = 1u << tile;
    result.landed = result.surface - BEND * depth / TILE_BLOCKS * waveSlope(result.surface);
    result.position = float4(causticsTexel(result.landed, tile) / CAUSTICS_SIZE * 2 - 1, 0, 1);
    return result;
}

[shader("fragment")]
float fragmentMain(Corner input) : SV_Target
{
    // The tile next to this one is another depth.
    static const float BORDER = float(TILE_BORDER) / TILE_TEXELS;
    if (any(input.landed < -BORDER) || any(input.landed > 1 + BORDER))
        discard;

    // How much of the surface the light of a texel comes from.
    float2 along = ddx(input.surface) * TILE_TEXELS;
    float2 across = ddy(input.surface) * TILE_TEXELS;
    return min(abs(along.x * across.y - along.y * across.x), MAX_LIGHT);
}
