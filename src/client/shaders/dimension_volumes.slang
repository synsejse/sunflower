// What drifts through the air of the Nether and the End and glows by itself. Both are noise in the world that a camera
// ray marches through, without any rays to trace.
module dimension_volumes;
import frame;
import noise;

// The storm thins out beyond these heights.
static const float STORM_BOTTOM = 28;
static const float STORM_TOP = 228;
static const float STORM_EDGE_BLOCKS = 24;
static const float STORM_RANGE = 224;
static const uint STORM_STEPS = 16;
static const float3 STORM_WIND = float3(1.9, 0.25, 1.1);
static const float STORM_EXTINCTION = 0.030;
static const float3 EMBER_LIGHT = float3(0.30, 0.075, 0.012);

static const float BEAM_HEIGHT = 68;
static const float BEAM_RANGE = 640;
static const uint BEAM_STEPS = 28;
static const float3 BEAM_VIOLET = float3(0.34, 0.11, 0.86);
static const float3 BEAM_MAGENTA = float3(0.78, 0.16, 0.74);
static const float3 BEAM_FIRE = float3(1.70, 0.52, 0.06);
static const float BEAM_GLOW = 0.0075;

// Where the middle of a step lies, and how long it is.
public struct MarchStep
{
    public float distance;
    public float length;

    // Steps grow with the distance, for an `exponent` above 1. `jitter` from 0 to 1 hides where they end.
    public __init(uint index, uint count, float jitter, float range, float exponent)
    {
        float share = (index + jitter) / count;
        distance = range * pow(share, exponent);
        length = range * exponent * pow(share, exponent - 1) / count;
    }
};

public float3 worldPosition(float3 direction, float distance)
{
    return frame.cameraWorldPosition + frame.eye + direction * distance;
}

// From 0 to 1, in billows of some 40 blocks with ragged edges.
float stormClouds(float3 position)
{
    float3 drifting = position - STORM_WIND * frame.seconds;
    float3 coarse = drifting * float3(0.021, 0.034, 0.021);
    // Bends the billows into streaks.
    coarse += 0.7 * valueNoise(coarse * 0.6 + float3(0, frame.seconds * 0.02, 0));
    float billows = valueNoise(coarse) * 0.58 + valueNoise(coarse * 2.7 + 5.3) * 0.28
        + valueNoise(drifting * 0.19 - float3(0, frame.seconds * 0.15, 0)) * 0.14;
    return smoothstep(0.42, 0.66, billows);
}

// Ash and embers in front of a surface at `distance`: their light, and what they let through of what is behind.
public float4 netherStorm(float3 direction, float distance, float jitter)
{
    float range = min(distance, STORM_RANGE);
    float3 light = 0;
    float transmittance = 1;
    for (uint i = 0; i < STORM_STEPS; i++)
    {
        MarchStep step = MarchStep(i, STORM_STEPS, jitter, range, 1.5);
        float3 position = worldPosition(direction, step.distance);
        float band = smoothstep(STORM_BOTTOM - STORM_EDGE_BLOCKS, STORM_BOTTOM, position.y)
            * smoothstep(STORM_TOP + STORM_EDGE_BLOCKS, STORM_TOP, position.y);
        // Leaves the air right around the camera clear.
        float density = band * smoothstep(2, 26, step.distance);
        if (density <= 0)
            continue;

        float clouds = stormClouds(position);
        float opacity = 1 - exp(-STORM_EXTINCTION * frame.volumetricIntensity * density * clouds * step.length);
        // Lava shines on the storm from below.
        float underglow = exp(-max(position.y - 32, 0) / 22);
        float3 glow = frame.dimensionColor * (0.05 + 1.05 * clouds * clouds) + EMBER_LIGHT * underglow * clouds;
        light += transmittance * opacity * glow;
        transmittance *= 1 - opacity;
    }
    return float4(light, transmittance);
}

// Curtains of light that stand in the void and slowly sway.
float3 beamLight(float3 position, float distance)
{
    float2 ground = position.xz * 0.0085;
    float time = frame.seconds * 0.035;
    float sway = valueNoise(float3(ground * 0.9 + 17.2, time));
    float folds = valueNoise(float3(ground * 1.6 + sway * 1.7, time * 1.4 + 3.1));
    // Thin lines where the noise crosses its middle.
    float ribbon = 1 - abs(folds * 2 - 1);
    ribbon *= ribbon;
    ribbon *= ribbon;
    ribbon *= ribbon;
    if (ribbon < 0.01)
        return 0;

    // Rays within a curtain, each of its own height.
    float rays = valueNoise(float3(position.xz * 0.085, time * 5));
    float tallness = lerp(34, 120, rays * sway * 2);
    float height = position.y - BEAM_HEIGHT;
    // Rounded off in the middle, where an edge would show as a line all around the horizon.
    float share = abs(height) / (height > 0 ? tallness : tallness * 0.55);
    float profile = exp(-share * share / (share + 0.4));
    float shimmer = 0.45 + 1.1 * rays * rays;

    float3 color = lerp(BEAM_VIOLET, BEAM_MAGENTA, smoothstep(0.35, 0.75, sway));
    float fire = smoothstep(0.48, 0.74, valueNoise(float3(position.xz * 0.021 + 40.5, time * 2)))
        * exp(-height * height / 2400);
    color = lerp(color, BEAM_FIRE, 0.85 * fire);
    return color * ribbon * profile * shimmer * smoothstep(30, 110, distance);
}

public float3 endBeams(float3 direction, float distance, float jitter)
{
    float range = min(distance, BEAM_RANGE);
    float3 light = 0;
    for (uint i = 0; i < BEAM_STEPS; i++)
    {
        MarchStep step = MarchStep(i, BEAM_STEPS, jitter, range, 1.35);
        float fade = 1 - step.distance / BEAM_RANGE;
        light += beamLight(worldPosition(direction, step.distance), step.distance) * step.length * fade;
    }

    float flash = frame.endFlashIntensity * pow(saturate(dot(direction, frame.endFlashDirection) * 0.5 + 0.5), 4);
    return light * BEAM_GLOW * lerp(1, float3(3.4, 2.6, 3.0), flash);
}
