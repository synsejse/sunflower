// What lies between the camera and a surface and looks the same whatever shades it: haze, the darkness of caves, the
// edge of the loaded world, and whatever the camera is submerged in. Nothing here marches along a ray. All light is
// over pi.
module fog;
import atmosphere;
import color;
import frame;
import sky;

// The Overworld's air is thickest up to sea level and thins out over the blocks above.
static const float HAZE_LEVEL = 63;
static const float HAZE_FADE_BLOCKS = 60;
// What is left of it on mountains.
static const float HIGH_HAZE = 0.3;

// How much of the light the thickest air takes away per block.
static const float NOON_HAZE = 0.0011;
static const float LOW_SUN_HAZE = 0.0034;
static const float NIGHT_HAZE = 0.0024;
static const float RAIN_HAZE = 0.0085;

static const float CAVE_FOG_BLOCKS = 52;
static const float NETHER_MAX_BORDER = 256;
static const float END_HAZE = 0.0011;

static const float3 LAVA_LIGHT = float3(1.10, 0.26, 0.03);
static const float3 SNOW_LIGHT = float3(0.62, 0.74, 0.88);
static const float LAVA_BLOCKS = 0.9;
static const float SNOW_BLOCKS = 1.3;
static const float WATER_BLOCKS = 34;

public struct Fog
{
    // What it adds itself.
    public float3 light;
    // The share of light from behind that comes through.
    public float transmittance;

    // Puts more of it in front of what is already there.
    [mutating]
    void cover(float3 color, float opacity)
    {
        light = lerp(light, color, opacity);
        transmittance *= 1 - opacity;
    }
};

// Integral over height of how thick the air is: 1 up to HAZE_LEVEL, then falling smoothly to HIGH_HAZE.
float hazeBelow(float height)
{
    float above = height - HAZE_LEVEL;
    float x = saturate(above / HAZE_FADE_BLOCKS);
    float fading = HAZE_FADE_BLOCKS * (x - x * x * x + 0.5 * x * x * x * x);
    return HIGH_HAZE * above + (1 - HIGH_HAZE) * (above < 0 ? above : fading);
}

// How thick the air is on average between the camera and a point this much higher.
float averageHaze(float rise)
{
    float height = frame.cameraWorldPosition.y;
    // Level rays would divide by zero, so they climb a little.
    rise = abs(rise) < 0.5 ? 0.5 : rise;
    return (hazeBelow(height + rise) - hazeBelow(height)) / rise;
}

// How fast the Overworld's air swallows light below HAZE_LEVEL at this time of day.
float hazeExtinction()
{
    float sunHeight = frame.sunDirection.y;
    float clear = lerp(LOW_SUN_HAZE, NOON_HAZE, smoothstep(0.05, 0.55, sunHeight));
    clear = lerp(NIGHT_HAZE, clear, smoothstep(-0.25, 0, sunHeight));
    return (clear + RAIN_HAZE * frame.rainLevel * (1 + 0.4 * frame.thunderLevel)) * frame.biomeHaze;
}

// Far enough away, air looks like the sky behind it. Below the horizon it keeps the color of the horizon.
float3 hazeColor(float3 direction)
{
    return skyColor(normalize(float3(direction.x, max(direction.y, 0.02), direction.z)));
}

// How much of the world's edge has vanished at this distance, all of it just before the last chunks end.
float borderOpacity(float3 direction, float distance)
{
    if (frame.dimension == DIM_NETHER)
    {
        // Thick smoke, which caves are full of from the start.
        float share = distance / min(frame.renderDistanceBlocks, NETHER_MAX_BORDER);
        return 1 - exp(-0.25 * share - 5 * share * share * share);
    }

    // Chunks are loaded by their horizontal distance.
    float share = distance * length(direction.xz) / frame.renderDistanceBlocks;
    return 1 - exp(-8 * pow(share, 10));
}

void addWorldFog(inout Fog fog, float3 direction, float distance, float openness)
{
    if (frame.dimension == DIM_OVERWORLD)
    {
        float opacity = 1 - exp(-hazeExtinction() * averageHaze(direction.y * distance) * distance);
        fog.cover(hazeColor(direction), opacity * openness);
        fog.cover(frame.caveFogColor, (1 - openness) * (1 - exp(-distance / CAVE_FOG_BLOCKS)));
    }
    else if (frame.dimension == DIM_END)
    {
        fog.cover(hazeColor(direction), 1 - exp(-END_HAZE * distance));
    }

    float border = borderOpacity(direction, distance);
    if (border > 1e-3)
        fog.cover(lerp(frame.caveFogColor, skyColor(direction), openness), border);
}

// Water takes on what light there is above it, less of it in the deep.
float3 waterLight()
{
    float3 tint = lerp(frame.underwaterColor, float3(0.03, 0.22, 0.34), 0.45);
    float daylight = luminance(skyAmbient(float3(0, 1, 0)));
    return tint * daylight * lerp(0.85, 0.22, frame.caveFactor);
}

// All fog on the way along a camera ray. `skyLight` is that of the surface at its end, which tells the inside of a cave
// from what lies outside of it. The sky has its own haze already, so `isSky` leaves that out.
public Fog fogAlong(float3 direction, float distance, float skyLight, bool isSky)
{
    Fog fog = { 0, 1 };
    if (frame.fog != 0)
    {
        switch (frame.cameraMedium)
        {
        case MEDIUM_WATER:
            fog.cover(waterLight(), 1 - exp(-pow(distance / WATER_BLOCKS, 1.25)));
            break;
        case MEDIUM_LAVA:
            fog.cover(LAVA_LIGHT, 1 - exp(-distance / LAVA_BLOCKS));
            break;
        case MEDIUM_POWDER_SNOW:
            fog.cover(SNOW_LIGHT * (0.05 + luminance(skyAmbient(float3(0, 1, 0)))), 1 - exp(-distance / SNOW_BLOCKS));
            break;
        default:
            if (!isSky)
                addWorldFog(fog, direction, distance, lerp(1, saturate(skyLight * 1.5), frame.caveFactor));
            break;
        }
    }

    // An effect of the game rather than a matter of looks, so no setting turns it off.
    if (frame.blindness > 0)
    {
        float range = lerp(frame.renderDistanceBlocks, frame.blindnessRange, frame.blindness);
        fog.cover(0, frame.blindness * smoothstep(0.25 * range, range, distance));
    }
    return fog;
}
