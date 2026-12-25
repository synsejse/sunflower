// The Nether storm and End beams use noise functions adapted from Complementary Shaders.
// Camera rays sample both volumes in world space, and end_beams_pass.slang the beams around the camera.
module dimension_volumes;
import air.air_layer;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import sky.atmosphere;

static const float STORM_MAX_RANGE = 256;
static const float STORM_STEP_BLOCKS = 8;
static const uint STORM_OCTAVES = 4;
// The storm is thickest here, thins out slowly above and ends soon below.
static const float STORM_BOTTOM = 28;
static const float STORM_HEIGHT = 200;
static const float STORM_STRENGTH = 0.4;

// How much light the air scatters along a ray.
public struct Scattering
{
    // All air up to this distance counts as 1.
    public float range;
    public float curve;

    public float upTo(float distance)
    {
        return smoothstep(0, 1, pow(min(distance / range, 1), curve));
    }
};

public static const Scattering END_AIR = { 1536, 0.55 };

static const float BEAM_CENTER = 68;
// Of the beams in their own color, whatever its hue: that of the violet in vanilla's End.
static const float BEAM_LUMINANCE = 0.1967;

public float3 worldPosition(float3 direction, float distance)
{
    return frame.cameraWorldPosition + frame.eye + direction * distance;
}

// How much one step through the storm adds to its opacity.
float stormDensity(float3 position, float distanceShare)
{
    float above = position.y - STORM_BOTTOM;
    float band = 1 - min(abs(above) * (above < 0 ? 10 : 1) / STORM_HEIGHT, 1);
    if (band <= 0)
        return 0;

    float wind = frac(frame.repetitions(7));
    float3 coordinate = position * 0.001;
    coordinate.y += coordinate.x;
    coordinate = (coordinate + noise3D(coordinate - wind) * 0.01) * float3(2.0, 0.5, 2.0);

    float density = 0;
    float fade = easeOut(max(1 - distanceShare, 0), 2);
    for (uint octave = 0; octave < STORM_OCTAVES; octave++)
    {
        density += pow(pow2(noise3D(coordinate + wind)) * band, 4) * fade;
        coordinate *= 2;
        wind *= -2;
    }
    return density;
}

// The storm between the camera and a surface at `distance`. What lies behind a translucent surface at
// `translucentDistance` takes on its color.
public AirLayer netherStorm(float3 direction, float distance, float translucentDistance, float transmission,
                            float jitter)
{
    if (frame.cameraMedium != Medium::Air)
        return AirLayer();

    float range = min(frame.renderDistanceBlocks, STORM_MAX_RANGE);
    uint stepCount = uint(range / STORM_STEP_BLOCKS);
    float stepTransmission = pow(max(transmission, 1e-3), 1.0 / stepCount);
    float3 color = frame.biomeColor * skyInStorm() * 3 * (1 - blindnessOrDarkness());
    float opacity = 0;
    for (uint i = 0; i < stepCount; i++)
    {
        float along = (i + 1 + jitter) * STORM_STEP_BLOCKS;
        if (along > distance)
            break;

        opacity += stormDensity(worldPosition(direction, along), along / range);
        if (along > translucentDistance)
        {
            color *= stepTransmission;
            opacity *= dot(stepTransmission, float3(0.299, 0.587, 0.114));
        }
    }
    opacity = saturate(opacity * STORM_STRENGTH * frame.volumetricIntensity);
    return AirLayer(color * opacity, 1 - opacity);
}

float beamNoise(float2 coordinate, float wind)
{
    return (sampleNoise(coordinate * 0.175 - wind).b * 0.5 + sampleNoise(coordinate * 0.04375 + wind * 0.5).b * 2
        + sampleNoise(coordinate * 0.7 - wind).b * 0.5) / 3;
}

// The light of the End's beams at a position, linear.
public float3 endBeams(float3 direction, float distance)
{
    float3 position = worldPosition(direction, distance);
    float farness = distance * length(direction.xz);

    // Flashes set the part of the horizon below them on fire.
    float2 towardsFlash = normalize(frame.endFlashDirection.xz + 1e-5);
    float2 towardsBeam = normalize(direction.xz + 1e-5);
    float flash = frame.endFlashIntensity * smoothstep(0, 512, farness)
        * pow(max(dot(towardsFlash, towardsBeam), 0), 32 - 24 * frame.lightshaftSense);
    float lessPurple = lerp(frame.lightshaftSense, 1.5, flash);
    float moreOrange = lerp(frame.lightshaftSense * 1.5, 1.5, flash);

    float wind = frame.repetitions(4);
    float2 coordinate = position.xz * 0.0007;
    float noise = beamNoise(coordinate, wind);
    float fire = sampleNoise(abs(coordinate * 0.1) - wind).b;

    float height = (2 * pow2(noise) + 0.04 * fire) * (250 + 0.5 * farness);
    float offset = abs(position.y - BEAM_CENTER);
    float profile = 0.5 * smoothstep(height, 0, offset) + 0.5 * smoothstep(4 * height, 0, offset);
    // Never 0, whose powers may not be a number.
    float glow = pow(max(pow2(noise) * 0.7 + 0.3 * fire, 1e-4), 1 - flash) * pow4(profile);
    glow = pow(max(glow, 1e-8), 1.75 * (1 - 0.4 * flash));

    float3 hue = frame.biomeColor * frame.biomeColor * frame.biomeColor;
    float3 purple = hue * (BEAM_LUMINANCE / luminance(hue) * (2.5 - lessPurple));
    float3 orange = END_ORANGE * (300 + 700 * moreOrange);
    float3 color = purple
        + orange * (0.0015 + 0.2 * smoothstep(0, 256, farness) * pow4(fire - 0.5));
    return glow * color * endBrightness() * (1 + smoothstep(0, 128, farness));
}
