// The waves on water, adapted from Complementary Shaders, and the image of the light that they bundle below them:
// caustics_pass.slang draws it and water_glass.slang reads it.
module waves;
import common.frame;

// Blocks after which all patterns on water repeat, so that positions can start over without a seam.
static const float WAVE_PERIOD = 1000;
static const float WAVE_SCALE = 0.032;
public static const float WAVE_SLOPE = 0.24;
// The waves that a person can step over, and those a quarter as wide on top of them. They pass each other.
public static const float WAVES_PER_POSITION = 2.5;
public static const float WAVES_SHARE = 1.70;
public static const float RIPPLES_SHARE = 0.75;
// The swell is four times as wide.
public static const float SWELL_SHARE = 2;
// How far light from above lands from where it would without a slope, per block of depth: 1 - 1 / 1.333, after Snell.
public static const float BEND = 0.25;

// Blocks after which both repeat, at any time. One tile of caustics is that wide.
public static const float TILE_BLOCKS = 1 / (WAVE_SCALE * WAVES_PER_POSITION);
// Caustics.java makes the image that these add up to.
public static const uint TILE_TEXELS = 512;
// A tile for the light 1, 2, 4, 8 and 16 blocks below the surface.
public static const uint TILES = 5;
// Around each tile, for the sampler.
public static const uint TILE_BORDER = 1;
public static const uint TILE_STRIDE = TILE_TEXELS + 2 * TILE_BORDER;
public static const float2 CAUSTICS_SIZE = float2(TILES * TILE_STRIDE, TILE_STRIDE);

// Blocks along the ground, which start over after WAVE_PERIOD.
public float2 groundPosition(float3 position)
{
    return fmod(frame.cameraWorldPosition.xz, WAVE_PERIOD) + position.xz;
}

// Where the waves are looked up, in the plane of the surface, and the same for the sides of still water.
public float2 wavePosition(float3 position)
{
    return WAVE_SCALE * (groundPosition(position) + (frame.cameraWorldPosition.y + position.y) * 2);
}

// Each scale of the waves adds another multiple of it. All of them are whole numbers after an hour.
public float2 waveWind()
{
    return float2(0, -frame.repetitions(72));
}

// From a place in a tile, from 0 to 1, to the texel in the image.
public float2 causticsTexel(float2 place, uint tile)
{
    return float2(tile * TILE_STRIDE, 0) + TILE_BORDER + place * TILE_TEXELS;
}
