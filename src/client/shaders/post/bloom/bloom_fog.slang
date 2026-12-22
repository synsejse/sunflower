// Complementary Shaders' bloom fog: distant things glow more where the air is thick, as if it scattered their light.
// Only the light that goes into the bloom is scaled, not the picture itself.
module bloom_fog;
import common.frame;
import common.math;
import sky.atmosphere;

static const float RAIN_GAIN = 8;
static const float NIGHT_GAIN = 3;
static const float CAVE_GAIN = 14;
static const float WATER_GAIN = 14;
static const float NETHER_GAIN = 14;
static const float NETHER_MAX_VIEW = 256;
// The gains belong to this strength of the bloom.
static const float USUAL_BLOOM_STRENGTH = 0.12;
static const float DARKNESS_BLOOM = 0.2;

// How much of the picture the bloom takes the place of, for the strength that the player has set.
public float bloomShare(float strength)
{
    return strength + DARKNESS_BLOOM * frame.darkness;
}

// The light of something at this distance is this many times as strong in the bloom.
public float bloomFogGain(float distance, float bloomStrength)
{
    float opacity;
    float gain;
    switch (frame.dimension)
    {
    case Dimension::Overworld:
    {
        bool underWater = frame.cameraMedium == Medium::Water;
        opacity = pow4(1 - exp(-distance * (underWater ? 0.06 : 0.02)));
        float openAir = pow2(frame.rainFactor) * RAIN_GAIN + (1 - frame.sunFactor) * NIGHT_GAIN;
        gain = underWater ? WATER_GAIN : openAir * frame.cameraSkyLight + skyPalette.caveShare * CAVE_GAIN;
        break;
    }
    case Dimension::Nether:
    {
        if (frame.cameraMedium != Medium::Air)
            return 1;

        float share = distance / clamp(min(frame.renderDistanceBlocks, NETHER_MAX_VIEW), 96, 512);
        opacity = 1 - exp(-8 * share * share * share);
        gain = NETHER_GAIN;
        break;
    }
    default:
        return 1;
    }
    return 1 + opacity * gain * bloomStrength / USUAL_BLOOM_STRENGTH;
}

// The share of bloom in the picture, relative to its strength: the Nether's smoke shows less of it close by and more
// far away.
public float bloomFogShare(float distance)
{
    if (frame.dimension != Dimension::Nether)
        return 1;

    float share = distance / clamp(min(frame.renderDistanceBlocks, NETHER_MAX_VIEW), 96, 256);
    float opacity = (1 - exp(-8 * pow4(share))) * (1 - blindnessOrDarkness());
    return lerp(0.7, 1.8, opacity);
}
