// The sky and the light it gives, as functions of the sun's height.
module sky;

// Cosine of the sun disc's angular radius, larger than the real one like vanilla's.
static const float SUN_COS_RADIUS = 0.9992;

static const float3 DAY_ZENITH = float3(0.10, 0.25, 0.70);
static const float3 DAY_HORIZON = float3(0.50, 0.68, 0.95);
static const float3 NIGHT_ZENITH = float3(0.004, 0.007, 0.018);
static const float3 NIGHT_HORIZON = float3(0.012, 0.018, 0.036);
static const float3 DAY_AMBIENT = float3(0.46, 0.55, 0.72);
// Stands in for the moon, which casts no light of its own.
static const float3 NIGHT_AMBIENT = float3(0.05, 0.07, 0.13);
static const float3 TWILIGHT = float3(1.00, 0.38, 0.12);

float daylight(float3 sun)
{
    return smoothstep(-0.2, 0.25, sun.y);
}

// Radiance of the sun's light on a surface that faces it. Reddens and fades as the sun sets.
public float3 sunLight(float3 sun)
{
    float3 color = lerp(float3(1.0, 0.45, 0.15), float3(1.0, 0.93, 0.82), smoothstep(0, 0.4, sun.y));
    return color * 2.6 * smoothstep(-0.02, 0.12, sun.y);
}

public float3 skyColor(float3 direction, float3 sun)
{
    float day = daylight(sun);
    float3 zenith = lerp(NIGHT_ZENITH, DAY_ZENITH, day);
    float3 horizon = lerp(NIGHT_HORIZON, DAY_HORIZON, day);
    float3 color = lerp(horizon, zenith, pow(saturate(direction.y), 0.5));

    // A warm band at the horizon on the sun's side while the sun is low.
    float low = saturate(1 - abs(sun.y + 0.02) / 0.3);
    float band = exp(-abs(direction.y) * 6) * pow(saturate(dot(direction, sun) * 0.5 + 0.5), 3);
    return lerp(color, TWILIGHT * lerp(0.25, 1, day), low * band * 0.85);
}

public float3 sunDisc(float3 direction, float3 sun)
{
    return dot(direction, sun) > SUN_COS_RADIUS ? 12 * float3(1.0, 0.85, 0.6) : 0;
}

// Light from the half of the sky a surface faces, without tracing what hides it.
public float3 skyAmbient(float3 normal, float3 sun)
{
    float day = daylight(sun);
    float3 above = lerp(NIGHT_AMBIENT, DAY_AMBIENT, day);
    float3 below = above * float3(0.45, 0.42, 0.38);
    return lerp(below, above, normal.y * 0.5 + 0.5);
}
