// The colors of sky, sun, moon, fog and shade at every time of day and in all weather: those of Complementary Unbound.
// All are gamma-encoded unless they say otherwise, as that is how the formulas mix them.
module atmosphere;
import color;
import frame;

static const float OCEAN_LEVEL = 61.9;
static const float3 LAVA_AMBIENT = float3(0.15, 0.06, 0.01);

public static const float3 END_SKY = float3(0.15675, 0.1155, 0.2475);
public static const float3 END_LIGHT = float3(0.68, 0.51, 1.07);
public static const float3 END_ORANGE = float3(1.0, 0.3, 0.0);

public T squared<T : IArithmetic>(T x)
{
    return x * x;
}

// From 0 to 1, steep at first. Higher powers are steeper.
public float easeOut(float x, float power)
{
    return 1 - pow(saturate(1 - x), power);
}

public float rainFactorSquared()
{
    return squared(frame.rainFactor);
}

public float invNoonFactorSquared()
{
    return squared(1 - frame.noonFactor);
}

public float blindnessOrDarkness()
{
    return max(frame.blindness, frame.darkness);
}

// How much of the surroundings is cave: the deeper the camera is and the less sky light it has.
public float caveFactor()
{
    float depth = clamp(1 - frame.cameraWorldPosition.y / OCEAN_LEVEL, 0, 1 - frame.cameraSkyLight);
    return lerp(depth, 1, frame.inSulfurCaves);
}

public float3 caveFogColor()
{
    float3 usual = float3(0.13, 0.13, 0.15) * (0.7 + 0.3 * frame.screenBrightness);
    return lerp(usual, float3(0.22, 0.25, 0.1), frame.inSulfurCaves);
}

public float3 waterFogColor()
{
    return pow(max(frame.vanillaFogColor, 0), float3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * frame.screenBrightness);
}

// The Overworld's sky overhead, above the horizon and below it.
public struct SkyGradient
{
    public float3 up;
    public float3 middle;
    public float3 down;
};

public float3 sunsetColor()
{
    return float3(1.45, 0.86, 0.5) - float3(0.8, 0.3, 0.0) * frame.rainFactor;
}

public SkyGradient daySky()
{
    float3 color = frame.vanillaSkyColor;
    float3 colorRoot = sqrt(color);
    // Thunder takes nearly all of vanilla's color away.
    float dryness = squared(1 - frame.rainStrength);
    float3 noonBase = lerp(max(colorRoot, float3(0.63, 0.67, 0.73)), colorRoot, dryness);
    float3 sunsetBase = lerp(max(color, frame.sunFactor * float3(0.265, 0.295, 0.35)), color, dryness);

    float3 middleWeather = float3(-0.1, -0.4, -0.6) + float3(0.0, 0.06, 0.12) * frame.noonFactor
        + frame.inSnowy * float3(-0.1, 0.3, 0.6) + frame.inDry * float3(-0.1, -0.2, -0.3);
    float3 downWeather = float3(-0.15, -0.3, -0.42) + float3(0.0, 0.02, 0.08) * frame.noonFactor
        + frame.inSnowy * float3(-0.25, -0.01, 0.25) + frame.inDry * float3(-0.05, -0.09, -0.1);

    SkyGradient noon;
    noon.up = pow(noonBase, 2.9) * (float3(0.85, 0.92, 0.81) + frame.rainFactor * float3(0.1, 0.0, 0.1));
    noon.middle = noonBase * (float3(1.4, 1.3, 1.3) + frame.rainFactor * middleWeather) + noon.up * 0.25;
    noon.down = noonBase * (0.9 + frame.rainFactor * downWeather) + noon.up * 0.25;

    float rain = rainFactorSquared();
    SkyGradient sunset;
    sunset.up = sunsetBase * (float3(0.72, 0.522, 0.47) + float3(0.1, 0.2, 0.35) * rain);
    sunset.middle = sunsetBase * (float3(1.8, 1.3, 1.2) + float3(0.15, 0.25, -0.05) * rain);
    sunset.down = sunsetColor() * 0.5 + 0.25 * sunset.middle;

    float lowSun = invNoonFactorSquared();
    return { lerp(noon.up, sunset.up, lowSun), lerp(noon.middle, sunset.middle, lowSun),
        lerp(noon.down, sunset.down, lowSun) };
}

public SkyGradient nightSky()
{
    float3 base = 0.9 * float3(0.07, 0.14, 0.24) * (1 - 0.5 * frame.rainFactor) + frame.vanillaSkyColor;
    float3 up = pow(base, 0.9) * 0.45;
    float3 middle = sqrt(up) * 0.65;
    return { up, middle, middle * float3(0.82, 0.82, 0.88) };
}

// Light of the sun or the moon at each time of day. The air shows other colors of it than the ground does.
struct LightColors
{
    float3 noon;
    float3 sunset;
    float3 night;
    float noonShare;
};

float3 celestialColor(LightColors colors)
{
    float daylight = squared(frame.sunVisibility);
    float3 day = lerp(colors.sunset, colors.noon, colors.noonShare);
    float3 clear = lerp(colors.night, day, daylight);

    float3 dayRain = float3(0.21, 0.16, 0.13) * 0.85 + frame.noonFactor * float3(0.0, 0.02, 0.06)
        + frame.inSnowy * float3(-0.06, 0.0, 0.04) + frame.inDry * float3(0.01, -0.035, -0.06);
    float3 nightRain = float3(0.03, 0.035, 0.05) * (0.5 + 0.5 * frame.screenBrightness);
    float lessShadow = 0.2 * (frame.inSnowy + frame.inDry);
    float3 rain = lerp(nightRain, dayRain * (1 - lessShadow), daylight) * 2.5;
    return lerp(clear, rain, frame.rainFactor);
}

// Of the light that comes from frame.lightDirection.
public float3 lightColor()
{
    if (frame.dimension == DIM_NETHER)
        return 0;
    if (frame.dimension == DIM_END)
        return END_LIGHT * (0.35 - 0.2 * frame.screenBrightness);

    LightColors ground;
    ground.noon = float3(0.65, 0.55, 0.375) * 2.05;
    ground.sunset = pow(float3(0.64, 0.45, 0.3), 2.5 - frame.noonFactor) * 5;
    ground.night = 0.9 * float3(0.15, 0.14, 0.20) * (0.4 + frame.screenBrightness * 0.4);
    ground.noonShare = frame.noonFactor;
    return celestialColor(ground);
}

// --- Milestone #6 ---
// The same light on the Overworld's clouds, which differs from that on the ground at night only.
public float3 cloudSunColor()
{
    LightColors clouds;
    clouds.noon = float3(0.65, 0.55, 0.375) * 2.05;
    clouds.sunset = pow(float3(0.64, 0.45, 0.3), 2.5 - frame.noonFactor) * 5;
    clouds.night = 0.9 * float3(0.11, 0.14, 0.20);
    clouds.noonShare = frame.noonFactor;
    return celestialColor(clouds);
}
// --- End of milestone #6 ---

// The same light as the Overworld's air scatters it.
public float3 lightshaftColor()
{
    LightColors air;
    air.noon = float3(0.4, 0.75, 1.3);
    air.sunset = pow(float3(0.62, 0.39, 0.24), 2.5 - frame.noonFactor) * 6.8;
    air.night = float3(0.08, 0.12, 0.23);
    air.noonShare = squared(frame.noonFactor);
    return celestialColor(air);
}

// Of the light that comes from everywhere under the open sky.
public float3 ambientColor()
{
    if (frame.dimension == DIM_NETHER)
        return (frame.netherColor + 0.5 * LAVA_AMBIENT) * (0.9 + 0.45 * frame.screenBrightness);
    if (frame.dimension == DIM_END)
        return END_LIGHT * (0.2 + 0.2 * frame.screenBrightness);

    float3 noon = pow(frame.vanillaSkyColor, 0.75) * 0.85;
    float3 sunset = noon * float3(1.21, 0.92, 0.76) * 0.95;
    float3 night = 0.9 * float3(0.09, 0.12, 0.17) * (1.55 + frame.screenBrightness * 0.77);
    float daylight = squared(frame.sunVisibility);
    float3 clear = lerp(night, lerp(sunset, noon, frame.noonFactor), daylight);

    float3 dayRain = float3(0.2, 0.2, 0.25) * (1.8 + 0.5 * frame.screenBrightness);
    float3 nightRain = float3(0.16, 0.20, 0.3) * (0.75 + 0.6 * frame.screenBrightness);
    float lessShadow = 0.2 * (frame.inSnowy + frame.inDry);
    float3 rain = lerp(nightRain, dayRain * (1 + lessShadow), daylight);
    return lerp(clear, rain, frame.rainFactor);
}

// What the Nether's lava and the End's flashes add to it for surfaces that face a direction.
public float3 ambientColorFrom(float3 direction)
{
    float3 color = ambientColor();
    if (frame.dimension == DIM_NETHER)
        return color + LAVA_AMBIENT * squared(max(-direction.y, 0)) * (0.7 + 0.35 * frame.screenBrightness);
    if (frame.dimension != DIM_END)
        return color;

    // Flashes light the island from high above the beams, wherever they are in the sky.
    float3 flash = normalize(float3(frame.endFlashDirection.x, 10, frame.endFlashDirection.z));
    float facing = pow(0.5 + 0.5 * dot(direction, flash), 4);
    return color + (END_ORANGE + END_LIGHT) * (frame.endFlashIntensity * 0.2 * facing);
}

// Radiance of the light from frame.lightDirection on a surface that faces it, linear and over pi. The formulas add it to
// the ambient light before they decode both, so on its own it is what it brings to the sum.
public float3 celestialLight()
{
    return celestialLight(1);
}

// --- Milestone #3 ---
// What is left of celestialLight if something tints the light, whose color `tint` multiplies gamma-encoded.
public float3 celestialShare(float3 tint)
{
    if (all(tint == 0) || all(tint == 1))
        return tint;

    float3 ambient = ambientColor();
    float3 light = lightColor();
    float3 dark = gammaToLinear(ambient);
    return (gammaToLinear(light * tint + ambient) - dark) / max(gammaToLinear(light + ambient) - dark, 1e-6);
}

// The color of highlights on water and glass in the Overworld.
public float3 highlightColor()
{
    return normalize(pow(max(lightColor(), 1e-4), 0.37)) * (0.3 + 1.5 * squared(frame.sunVisibility))
        * (1 - 0.85 * frame.rainFactor) * frame.lightStrength;
}

// --- Milestone #7 ---
// The same with more of it, as the formulas give to some foliage.
public float3 celestialLight(float boost)
{
    float3 ambient = ambientColor();
    return (gammaToLinear(lightColor() * boost + ambient) - gammaToLinear(ambient)) * frame.lightStrength;
}
// --- Milestone #7 end ---

// How bright highlights are, which is all that the phase of the moon changes.
public float highlightStrength()
{
    if (frame.dimension != DIM_OVERWORLD || frame.moonPhase == 0)
        return 1;
    return squared(lerp(frame.moonPhase == 4 ? 0.6 : 0.85, 1, squared(frame.sunVisibility)));
}
