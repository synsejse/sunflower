// How the wind moves foliage: the waves of Complementary Unbound.
module waving;
import geometry.vertex_light_word;

// Mirrored in FoliageWind, 32 bytes both as a uniform and as a push constant.
public struct FoliageWind
{
    // Where the camera is among the waves. They repeat after FoliageWind.PERIOD_BLOCKS.
    public float3 camera;
    public float seconds;
    // From 0 to 1.
    public float leafStrength;
    public float plantStrength;
    float2 padding;
};

// Blocks from the camera between which waves fade out, as foliage beyond doesn't move. The latter is
// WavingFoliage.REACH_BLOCKS.
static const float WAVE_FADE_START = 36;
static const float WAVE_END = 48;

static const float WAVE_SPEED = 170;
static const float WAVE_SIZE = 0.1;

// FoliageWind.PERIOD_BLOCKS depends on the factors of x and z here and in windOffset.
float3 windWave(float3 position, float time)
{
    float size = sin(time * 0.0027 + position.x + position.y) * 0.04 + 0.04;
    float gustA = sin(time * 0.0127);
    float gustB = sin(time * 0.0089);
    float gustC = sin(time * 0.0114);
    return size * float3(
        sin(time * 0.0224 + gustB + gustC + position.x - position.z + position.y),
        sin(time * 0.0015 + gustC + gustA + position.x),
        sin(time * 0.0063 + gustA + gustB - position.x + position.z + position.y));
}

// How far a vertex is from where it rests. `restPosition` is relative to the camera.
public float3 windOffset(FoliageWind wind, float3 restPosition, LightWord word)
{
    FoliageWave wave = word.wave;
    float strength = wave == FoliageWave::Leaves ? wind.leafStrength : wind.plantStrength;
    strength *= word.waveStrength * WAVE_SIZE;
    strength *= 1 - smoothstep(WAVE_FADE_START, WAVE_END, length(restPosition));
    if (strength <= 0)
        return 0;

    float time = wind.seconds * WAVE_SPEED;
    float3 position = wind.camera + restPosition;
    if (wave == FoliageWave::Leaves)
        return windWave(position * float3(0.75, 0.375, 0.75), time) * float3(4, 3, 8) * strength;
    if (wave == FoliageWave::Plant)
        return windWave(position * float3(1, 0.5, 1), time) * float3(3, 0, 8) * strength;

    float3 offset = windWave(position, time);
    return float3(offset.x * 8 + offset.y * 4, 0, offset.z * 3) * strength;
}
