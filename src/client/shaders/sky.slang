// The sky of each dimension, and the light of whatever stands in it. All light is over pi.
module sky;
import atmosphere;
import celestial;
import color;
import frame;
import noise;

static const float3 EMBER = float3(1.00, 0.30, 0.06);
// Light that has bounced around in the Nether's haze until it lost the haze's color.
static const float NETHER_FLOOR = 0.010;
// Fog shows the haze nearly everywhere, where it would drown the caves in its full brightness.
static const float NETHER_HAZE_SHOWN = 0.45;

static const float3 END_VOID = float3(0.014, 0.007, 0.036);
static const float3 END_HORIZON = float3(0.150, 0.045, 0.215);
static const float3 END_LIGHT = float3(0.40, 0.30, 0.76);

// How much more the sky lights surfaces than it shows, in the order of DIM_*. It stands in for the many bounces that
// nothing traces, above all in the Nether's closed caves.
static const float DIFFUSE_GAIN[3] = { 1.8, 4.0 / NETHER_HAZE_SHOWN, 1.7 };
// Those bounces mix colors too. Without this, red netherrack would be black in a teal haze.
static const float DIFFUSE_GRAY[3] = { 0.25, 0.45, 0.25 };

// Smoky towards the ceiling, lit by lava from below.
float3 netherSky(float3 direction)
{
    float ceiling = smoothstep(0, 0.8, direction.y);
    float underglow = smoothstep(0.25, -0.5, direction.y);
    return NETHER_HAZE_SHOWN * (frame.dimensionColor * (lerp(1, 0.35, ceiling) + 0.4 * underglow)
        + EMBER * 0.028 * underglow + NETHER_FLOOR);
}

float3 endSky(float3 direction)
{
    return END_VOID + END_HORIZON * exp(-4.5 * abs(direction.y));
}

float3 diffuseLight(float3 skyLight)
{
    return lerp(skyLight, luminance(skyLight), DIFFUSE_GRAY[frame.dimension]) * DIFFUSE_GAIN[frame.dimension];
}

float3 sky(float3 direction, float glare)
{
    switch (frame.dimension)
    {
    case DIM_NETHER:
        return netherSky(direction);
    case DIM_END:
        return endSky(direction);
    default:
        return overworldSky(direction, glare);
    }
}

// Without the sun, the moon and the stars, which are too small for random rays to find them reliably.
public float3 skyColor(float3 direction)
{
    return sky(direction, 1);
}

// As it looks.
public float3 skyWithDisc(float3 direction)
{
    return skyColor(direction) + celestialDetail(direction);
}

// Light from one direction of the sky that a diffuse ray found.
public float3 skyLightFrom(float3 direction)
{
    return diffuseLight(skyColor(direction));
}

// Light from the half of the sky that a surface faces, without tracing what hides it. Two directions 45 degrees to
// either side of its normal stand for all of them.
public float3 skyAmbient(float3 normal)
{
    float3 tangent = mul(basisAround(normal), float3(1, 0, 0));
    return diffuseLight(0.5 * (sky(normalize(normal + tangent), 0) + sky(normalize(normal - tangent), 0)));
}

// Radiance of the light from frame.lightDirection on a surface that faces it.
public float3 celestialLight()
{
    if (frame.dimension == DIM_END)
        return END_LIGHT * frame.lightStrength;

    bool isSun = dot(frame.lightDirection, frame.sunDirection) > 0;
    return (isSun ? sunlight() : moonlight()) * frame.lightStrength;
}
