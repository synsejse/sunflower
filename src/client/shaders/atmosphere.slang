// The Overworld's air: what it scatters of the sun's and the moon's light, and what it lets through. Single scattering
// in a flat layer of air has an exact solution, so nothing here marches along a ray. All light is over pi.
module atmosphere;
import frame;

// Optical depths of the whole air overhead, for red, green and blue.
static const float3 RAYLEIGH = float3(0.029, 0.104, 0.355);
// More than the real ozone layer, which is what keeps the sky blue above a low sun.
static const float3 OZONE = float3(0.017, 0.049, 0.002);
static const float MIE = 0.030;
static const float3 EXTINCTION = RAYLEIGH + MIE;
// Low light meets more dust, which spreads the sunset wide around the sun and reddens it further.
static const float3 DUST_TINT = float3(1.0, 0.61, 0.28);
static const float DUST = 1.9;
static const float CLEAR_AIR_DUST = 0.12;

// Light before it enters the air.
static const float3 SUN_LIGHT = float3(2.95, 2.90, 3.00);
static const float3 MOON_LIGHT = float3(0.40, 0.55, 0.86);
// A moonlit sky that scatters as much as a sunlit one drowns the moon.
static const float MOON_SCATTERING = 0.18;
// Starlight and airglow, for nights without a moon.
static const float3 NIGHT_GLOW = float3(0.005, 0.0075, 0.019);

static const float3 OVERCAST_DAY = float3(0.27, 0.32, 0.39);
static const float3 OVERCAST_NIGHT = float3(0.012, 0.017, 0.028);
// What still shines through the thickest rain clouds.
static const float RAIN_OPACITY = 0.92;
static const float3 GROUND_TINT = float3(0.32, 0.30, 0.28);

// How much air light crosses from a height (the sine of its elevation), 1 from straight above. Stays smooth and finite
// below the horizon, where the real number explodes.
float lightAirMass(float height)
{
    height = max(height, -0.05);
    return 1 / (height + 0.07 * exp(-9 * height));
}

// The share of light that arrives from this height. Reddens towards the horizon.
public float3 transmittance(float height)
{
    return exp(-(EXTINCTION + OZONE) * lightAirMass(height));
}

// Full moon 1, new moon 0.35. Never dark, as nights would have no shadows then.
public float moonBrightness()
{
    static const float BRIGHTNESS[5] = { 1, 0.8, 0.8, 0.6, 0.35 };
    uint fromFull = min(frame.moonPhase, 8 - frame.moonPhase);
    return BRIGHTNESS[fromFull];
}

public float3 sunlight()
{
    return SUN_LIGHT * transmittance(frame.sunDirection.y);
}

// Reddens less than it would, as a brown moonrise only looks like a sunset that won't end.
public float3 moonlight()
{
    return MOON_LIGHT * pow(transmittance(-frame.sunDirection.y), 0.35) * moonBrightness();
}

// Henyey-Greenstein, 1 on average over all directions.
public float forwardScattering(float cosAngle, float eccentricity)
{
    float squared = eccentricity * eccentricity;
    return (1 - squared) / pow(1 + squared - 2 * eccentricity * cosAngle, 1.5);
}

// What the air sends down a view direction of the light from `source`. `glare` scales the glow around it.
float3 scatteredLight(float3 direction, float3 source, float3 light, float glare)
{
    float twilight = smoothstep(-0.32, 0.08, source.y);
    if (twilight <= 0)
        return 0;

    // Rounded off at the horizon, so that no edge shows there.
    float height = 0.5 * (direction.y + sqrt(direction.y * direction.y + 0.002));
    float viewMass = 1 / (height + 0.11);
    float lightMass = lightAirMass(source.y);

    // The integral of light that scatters at some depth and loses some on both ways, exp(-a) * (1 - exp(-x)) / x.
    float3 x = EXTINCTION * (viewMass - lightMass);
    float3 decay = select(abs(x) < 0.02, 1 - x / 2, (1 - exp(-x)) / select(abs(x) < 0.02, 1, x));
    float3 once = viewMass * exp(-EXTINCTION * lightMass) * decay;

    float cosAngle = dot(direction, source);
    float rayleigh = 0.75 * (1 + cosAngle * cosAngle);
    float clear = smoothstep(0, 0.35, source.y);
    float glow = 0.22 * forwardScattering(cosAngle, 0.82)
        + lerp(DUST, CLEAR_AIR_DUST, clear) * forwardScattering(cosAngle, 0.55);
    float3 mie = 0.3 + glare * glow * lerp(DUST_TINT, 1, clear);

    // Light that scattered more than once comes from everywhere and has reddened less. Kept from washing out the
    // horizon of a sunset.
    float3 again = exp(-(RAYLEIGH * 0.3 + OZONE) * lightMass)
        * (1 - exp(-EXTINCTION * min(viewMass, lerp(1.2, 4, clear)))) * RAYLEIGH / EXTINCTION;

    float3 scattered = once * (RAYLEIGH * rayleigh + MIE * mie) * 1.35 + again * 1.15;
    return light * exp(-OZONE * lightMass) * scattered * 0.25 * pow(twilight, 1.5);
}

float3 overcast(float3 direction)
{
    float day = smoothstep(-0.16, 0.45, frame.sunDirection.y);
    float3 clouds = OVERCAST_DAY * day + OVERCAST_NIGHT * (0.5 + 0.5 * moonBrightness());
    return clouds * (1 - 0.68 * frame.thunderLevel) * (0.75 + 0.4 * saturate(direction.y));
}

// The sky without the discs of sun and moon. A `glare` of 0 leaves out the glow around them too.
public float3 overworldSky(float3 direction, float glare)
{
    float3 sky = scatteredLight(direction, frame.sunDirection, SUN_LIGHT, glare)
        + scatteredLight(direction, -frame.sunDirection, MOON_LIGHT * moonBrightness() * MOON_SCATTERING, glare)
        + NIGHT_GLOW * (1 + 0.8 * exp(-5 * max(direction.y, 0)));
    sky = lerp(sky * frame.dimensionColor, overcast(direction), frame.rainLevel * RAIN_OPACITY);

    // Below the horizon lies ground that is too far away to be loaded.
    return sky * lerp(1, GROUND_TINT, smoothstep(0, -0.6, direction.y));
}
