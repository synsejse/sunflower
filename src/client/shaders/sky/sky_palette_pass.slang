// Works out the colors of this moment, which all other passes of the frame read. The base formulas are those of
// Complementary Unbound for every time of day and all weather. They mix colors gamma-encoded, and so does SkyPalette
// unless it says otherwise.
import common.color;
import common.frame;
import common.math;
import sky.atmosphere;

// SkyPalettePass binds it. The other passes read it as a uniform buffer, whose layout differs from the usual one here.
[[vk::binding(0, 1)]] RWStructuredBuffer<SkyPalette, Std140DataLayout> paletteOutput;

static const float OCEAN_LEVEL = 61.9;
// The weight of the sky overhead in what it looks like on average.
static const float UP_SHARE = 0.5;
// How bright lightning is on the land where all of its light arrives, about as the sun at noon.
static const float LIGHTNING_ON_LAND = 1.3;
// How much of the light of the sun or the moon rain clouds scatter.
static const float RAIN_CLOUD_SCATTERING = 0.85;
// Where the sun is when night has come and when the blue hour is at its height, see applyDayPhases.
static const float NIGHT_HEIGHT = -0.31;
static const float BLUE_HEIGHT = -0.11;

// The deeper the camera is and the less sky light it has, the more of the surroundings is cave.
float caveShare()
{
    float depth = clamp(1 - frame.cameraWorldPosition.y / OCEAN_LEVEL, 0, 1 - frame.cameraSkyLight);
    return lerp(depth, 1, frame.inSulfurCaves);
}

// Cave fog can tint the light that reaches us. The light in the air itself comes from the volumetric pass.
float3 caveAbsorption(float share)
{
    float3 usual = float3(0.13, 0.13, 0.15) * frame.biomeColor * (0.7 + 0.3 * frame.screenBrightness);
    float3 tint = lerp(usual, float3(0.22, 0.25, 0.1), frame.inSulfurCaves);
    return share * (1 - saturate(tint));
}

float3 waterFog()
{
    return pow(max(frame.vanillaFogColor, 0), float3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * frame.screenBrightness);
}

float3 sunsetColor()
{
    return float3(1.45, 0.86, 0.5) - float3(0.8, 0.3, 0.0) * frame.rainFactor;
}

SkyGradient daySky()
{
    float3 color = frame.vanillaSkyColor;
    float3 colorRoot = sqrt(color);
    // Rain takes nearly all of vanilla's color away.
    float dryness = pow2(1 - frame.rainStrength);
    float3 noonBase = lerp(max(colorRoot, float3(0.63, 0.67, 0.73)), colorRoot, dryness);
    float3 sunsetBase = lerp(max(color, frame.sunFactor * float3(0.265, 0.295, 0.35)), color, dryness);

    // Rain is gray while the sun is high, snow blue and sandstorms brown.
    float3 middleWeather = float3(-0.1, -0.4, -0.6) + float3(-0.26, 0.08, 0.24) * frame.noonFactor;
    middleWeather = lerp(middleWeather, float3(-0.2, -0.1, 0.0) + float3(0.0, 0.06, 0.12) * frame.noonFactor,
        frame.inSnowy);
    middleWeather = lerp(middleWeather, float3(-0.2, -0.6, -0.9) + float3(0.0, 0.06, 0.12) * frame.noonFactor,
        frame.inDry);
    float3 downWeather = float3(-0.15, -0.3, -0.42) + float3(-0.10, 0.03, 0.14) * frame.noonFactor;
    downWeather = lerp(downWeather, float3(-0.4, -0.31, -0.17) + float3(0.0, 0.02, 0.08) * frame.noonFactor,
        frame.inSnowy);
    downWeather = lerp(downWeather, float3(-0.2, -0.39, -0.52) + float3(0.0, 0.02, 0.08) * frame.noonFactor,
        frame.inDry);

    SkyGradient noon;
    noon.up = pow(noonBase, 2.9) * (float3(0.85, 0.92, 0.81) + frame.rainFactor * float3(0.1, 0.0, 0.1));
    noon.middle = noonBase * (float3(1.4, 1.3, 1.3) + frame.rainFactor * middleWeather) + noon.up * 0.25;
    noon.down = noonBase * (0.9 + frame.rainFactor * downWeather) + noon.up * 0.25;

    float rain = pow2(frame.rainFactor);
    SkyGradient sunset;
    sunset.up = sunsetBase * (float3(0.72, 0.522, 0.47) + float3(0.1, 0.2, 0.35) * rain);
    sunset.middle = sunsetBase * (float3(1.8, 1.3, 1.2) + float3(0.15, 0.25, -0.05) * rain);
    sunset.down = sunsetColor() * 0.5 + 0.25 * sunset.middle;

    float lowSun = pow2(1 - frame.noonFactor);
    return { lerp(noon.up, sunset.up, lowSun), lerp(noon.middle, sunset.middle, lowSun),
        lerp(noon.down, sunset.down, lowSun) };
}

SkyGradient nightSky()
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
    float daylight = pow2(frame.sunVisibility);
    float3 day = lerp(colors.sunset, colors.noon, colors.noonShare);
    float3 clear = lerp(colors.night, day, daylight);

    float3 dayRain = float3(0.21, 0.16, 0.13) * 0.85 + frame.noonFactor * float3(-0.012, 0.03, 0.062)
        + frame.inSnowy * float3(-0.06, 0.0, 0.04) + frame.inDry * float3(0.01, -0.035, -0.06);
    float3 nightRain = float3(0.03, 0.035, 0.05) * (0.5 + 0.5 * frame.screenBrightness);
    float lessShadow = 0.2 * (frame.inSnowy + frame.inDry);
    float3 rain = lerp(nightRain, dayRain * (1 - lessShadow), daylight) * 2.5;
    return lerp(clear, rain, frame.rainFactor);
}

// The Overworld's light on the ground and on clouds, which only differ at night.
float3 directColor(float3 night)
{
    LightColors colors;
    colors.noon = float3(0.65, 0.55, 0.375) * 2.05;
    colors.sunset = pow(float3(0.64, 0.45, 0.3), 2.5 - frame.noonFactor) * 5;
    colors.night = night;
    colors.noonShare = frame.noonFactor;
    return celestialColor(colors);
}

// Of the light on the land of the End, a share of biomeColor.
float3 endLight()
{
    return lerp(frame.biomeColor, sqrt(luminance(pow2(frame.biomeColor))), frame.endLightGrey);
}

float3 lightColor()
{
    if (frame.dimension == Dimension::Nether)
        return 0;
    if (frame.dimension == Dimension::End)
        return endLight() * (0.35 - 0.2 * frame.screenBrightness);
    return directColor(0.9 * float3(0.15, 0.14, 0.20) * (0.4 + frame.screenBrightness * 0.4));
}

// What the Overworld's air scatters of it.
float3 lightshaftColor()
{
    LightColors air;
    air.noon = float3(0.4, 0.75, 1.3);
    air.sunset = pow(float3(0.62, 0.39, 0.24), 2.5 - frame.noonFactor) * 6.8;
    air.night = float3(0.08, 0.12, 0.23);
    air.noonShare = pow2(frame.noonFactor);
    return celestialColor(air);
}

float3 ambientColor()
{
    if (frame.dimension == Dimension::Nether)
        return (frame.biomeColor + 0.5 * LAVA_AMBIENT) * (0.9 + 0.45 * frame.screenBrightness);
    if (frame.dimension == Dimension::End)
        return endLight() * (0.2 + 0.2 * frame.screenBrightness);

    float3 noon = pow(frame.vanillaSkyColor, 0.75) * 0.85;
    float3 sunset = noon * float3(1.21, 0.92, 0.76) * 0.95;
    float3 night = 0.9 * float3(0.09, 0.12, 0.17) * (1.55 + frame.screenBrightness * 0.77);
    float daylight = pow2(frame.sunVisibility);
    float3 clear = lerp(night, lerp(sunset, noon, frame.noonFactor), daylight);

    float3 dayRain = float3(0.2, 0.2, 0.25) * (1.8 + 0.5 * frame.screenBrightness);
    float3 nightRain = float3(0.16, 0.20, 0.3) * (0.75 + 0.6 * frame.screenBrightness);
    float lessShadow = 0.2 * (frame.inSnowy + frame.inDry);
    float3 rain = lerp(nightRain, dayRain * (1 + lessShadow), daylight);
    return lerp(clear, rain, frame.rainFactor);
}

// The y component of the unit direction is the sine of the sun's elevation. The same colors run backwards at dawn.
// Adjacent phases share a smooth transition. Rain leaves more of the biome's overcast palette in place.
void applyDayPhases(inout SkyPalette palette)
{
    static const float GOLD_HEIGHT = 0.125;
    static const float DAY_HEIGHT = 0.40;

    float height = frame.sunDirection.y;
    float toBlue = smoothstep(NIGHT_HEIGHT, BLUE_HEIGHT, height);
    float toSunset = smoothstep(BLUE_HEIGHT, 0, height);
    float toGold = smoothstep(0, GOLD_HEIGHT, height);
    float toDay = smoothstep(GOLD_HEIGHT, DAY_HEIGHT, height);
    float clear = 1 - frame.rainFactor;
    float day = clear * toDay;
    float gold = clear * (toGold - toDay);
    float sunset = clear * (toSunset - toGold);
    float blue = clear * (toBlue - toSunset);
    float night = clear * (1 - toBlue);

    // Keep daylight neutral on stone and snow. At a low sun, separate amber direct light from cooler shade.
    palette.day.up *= 1 + day * float3(-0.24, -0.09, 0.06);
    palette.day.middle *= 1 + day * float3(-0.12, -0.03, 0.04);
    palette.light *= 1 + day * float3(-0.08, 0.02, 0.21) + gold * float3(0.06, 0.13, -0.14);
    palette.ambient *= 1 + gold * float3(-0.16, 0.03, 0.22);
    palette.lightshaft *= 1 + gold * float3(-0.27, -0.08, -0.14);
    palette.cloudLight *= 1 + day * float3(-0.07, 0.03, 0.16) + gold * float3(0.02, 0.16, 0.04);

    // High clouds still catch the sun when the ground is in shade. Only a narrow strip of warm sky lingers below.
    palette.horizonFocus = 0.45 * gold + 0.75 * sunset + blue;
    palette.sunset = palette.sunset * (1 - gold - sunset - blue)
        + gold * float3(1.48, 0.98, 0.46) + sunset * float3(1.67, 0.63, 0.36) + blue * float3(1.15, 0.52, 0.37);
    palette.day.up = lerp(palette.day.up, float3(0.23, 0.18, 0.49), sunset);
    palette.day.middle = lerp(palette.day.middle, float3(0.94, 0.42, 0.61), sunset);
    palette.day.down = lerp(palette.day.down, float3(0.94, 0.42, 0.38), sunset);
    palette.cloudAmbient += sunset * float3(0.11, 0.035, 0.16);
    palette.cloudLight *= 1 + sunset * float3(0.25, -0.30, 0.15);
    palette.ambient += sunset * float3(0.055, 0.035, 0.11);

    // Both gradients contribute below the horizon. Cool the haze and reflected sky together with the open air.
    palette.day.up = lerp(palette.day.up, float3(0.08, 0.17, 0.48), blue);
    palette.day.middle = lerp(palette.day.middle, float3(0.43, 0.49, 0.87), blue);
    palette.day.down = lerp(palette.day.down, float3(0.36, 0.46, 0.81), blue);
    palette.night.up = lerp(palette.night.up, float3(0.055, 0.12, 0.33), blue);
    palette.night.middle = lerp(palette.night.middle, float3(0.14, 0.22, 0.43), blue);
    palette.ambient *= 1 + blue * float3(0.02, 0.24, 0.57);
    palette.cloudAmbient += blue * float3(0.05, 0.09, 0.23);
    palette.cloudLight += blue * float3(0.15, 0.08, 0.17);

    // Let moonlit edges stand out against darker sky light without dimming the stars or light-emitting blocks.
    palette.night.up *= 1 + night * float3(-0.22, -0.16, 0.02);
    palette.night.middle *= 1 + night * float3(-0.23, -0.18, -0.03);
    palette.ambient *= 1 + night * float3(-0.18, -0.12, -0.04);
    palette.light *= 1 + night * float3(0.12, 0.40, 0.28);
    palette.cloudLight *= 1 + night * float3(0.02, 0.14, 0.23);
}

// The fog of a biome colors the haze at the horizon, and half as much what lies above.
void applyBiome(inout SkyPalette palette)
{
    float3 above = lerp(1, frame.biomeColor, 0.5);
    palette.day.middle *= above;
    palette.night.middle *= above;
    palette.day.down *= frame.biomeColor;
    palette.night.down *= frame.biomeColor;
}

// Thick clouds leave less of the light, and what is left of it is colder. Withers do the same to every dimension.
void applyThunderstorm(inout SkyPalette palette)
{
    float3 sky = skyInStorm();
    palette.day.up *= sky;
    palette.day.middle *= sky;
    palette.day.down *= sky;
    palette.cloudAmbient *= sky;
    palette.cloudLight *= sky;
    palette.sunset *= sky;
    palette.waterFog *= sky;

    float3 night = lerp(1, float3(0.75, 0.78, 0.82), frame.thunderFactor);
    palette.night.up *= night;
    palette.night.middle *= night;
    palette.night.down *= night;

    palette.ambient *= lerp(1, float3(0.70, 0.73, 0.79), frame.thunderFactor);
    float direct = lerp(1, 0.6, frame.thunderFactor);
    palette.light *= direct;
    palette.lightshaft *= direct;
}

// What rain clouds scatter arrives from the whole sky, so hardly any light is left to cast shadows. Level ground stays
// as bright as it was.
void scatterInRainClouds(inout SkyPalette palette)
{
    float3 ambient = gammaToLinear(palette.ambient);
    float3 direct = gammaToLinear(palette.light + palette.ambient) - ambient;
    float3 scattered = direct * (RAIN_CLOUD_SCATTERING * frame.rainFactor);

    ambient += scattered * abs(frame.sunDirection.y) * frame.sunIntensity;
    palette.ambient = linearToGamma(ambient);
    palette.light = linearToGamma(ambient + direct - scattered) - palette.ambient;
}

// Takes the same share of all that the night has in light. The blue hour keeps its own.
void darkenNight(inout SkyPalette palette)
{
    float night = 1 - smoothstep(NIGHT_HEIGHT, BLUE_HEIGHT, frame.sunDirection.y);
    float light = lerp(1, frame.nightBrightness, night);
    palette.nightLight = light;
    palette.light *= light;
    palette.ambient *= light;
    palette.lightshaft *= light;
    palette.cloudAmbient *= light;
    palette.cloudLight *= light;
    palette.waterFog *= light * easeOut4(frame.cameraSkyLight);
    palette.sunset *= light;
    palette.day.up *= light;
    palette.day.middle *= light;
    palette.day.down *= light;
    palette.night.up *= light;
    palette.night.middle *= light;
    palette.night.down *= light;
}

[shader("compute")]
[numthreads(1, 1, 1)]
void main()
{
    SkyPalette palette;
    palette.light = lightColor();
    palette.ambient = ambientColor();
    palette.lightshaft = lightshaftColor();
    palette.caveShare = caveShare();
    palette.caveAbsorption = caveAbsorption(palette.caveShare);
    palette.waterFog = waterFog();
    palette.sunset = sunsetColor();
    palette.day = daySky();
    palette.night = nightSky();

    float3 rainCloud = lerp(palette.night.middle, palette.day.middle * 0.875 + 0.375 * palette.day.up, frame.sunFactor);
    float daylight = pow2(frame.sunVisibility);
    palette.cloudAmbient = lerp(
        palette.ambient * (daylight * (0.55 + float3(0.2, 0.1, 0) * frame.noonFactor) + 0.35), rainCloud * 0.5,
        frame.rainFactor);
    palette.cloudLight = lerp(
        directColor(0.9 * float3(0.11, 0.14, 0.20)) * (1.3 + float3(0.1, -0.1, -0.3) * frame.noonFactor),
        rainCloud * 0.45, frame.noonFactor * frame.rainFactor);

    palette.horizonFocus = 0;
    palette.nightLight = 1;
    if (frame.dimension == Dimension::Overworld)
    {
        applyDayPhases(palette);
        applyBiome(palette);
    }
    applyThunderstorm(palette);
    if (frame.dimension == Dimension::Overworld)
    {
        scatterInRainClouds(palette);
        darkenNight(palette);
        if (frame.lightningLight > 0)
            palette.light = LIGHTNING_COLOR * (LIGHTNING_ON_LAND * frame.lightningLight);
    }

    palette.linearAmbient = gammaToLinear(palette.ambient);
    float3 up = lerp(palette.night.up, palette.day.up, frame.sunFactor);
    float3 middle = lerp(palette.night.middle, palette.day.middle, frame.sunFactor);
    palette.averageLuminance = luminance(gammaToLinear(lerp(middle, up, UP_SHARE)));

    paletteOutput[0] = palette;
}
