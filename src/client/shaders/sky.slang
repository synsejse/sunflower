// The sky of each dimension, as it looks and as it lights the world.
module sky;
import atmosphere;
import celestial;
import color;
import frame;
import night_sky;
import noise;

// Brighter discs than this would leave sparks in reflections that nothing smooths out.
static const float MAX_REFLECTED_DISC = 12;
// How much the light of the Overworld's sky depends on where it comes from. The rest is the same from everywhere, as in
// Complementary Shaders.
static const float DIRECTIONALITY = 0.5;
// The weight of the sky overhead in what it looks like on average.
static const float UP_SHARE = 0.5;

// The Overworld's sky without any light source or fog in it. Darker below the horizon if there is `ground`.
float3 clearSky(float3 direction, bool ground)
{
    SkyGradient day = daySky();
    SkyGradient night = nightSky();
    float height = direction.y;
    float cosSun = dot(direction, frame.sunDirection);
    float towardsSun = squared(max(cosSun, 0));
    float nearSun = squared(towardsSun);
    float nearMoon = squared(squared(max(-cosSun, 0)));
    float darkness = easeOut(frame.nightFactor, 4);
    float moonGlow = easeOut(darkness, 4) * 0.4;

    float3 up = lerp(night.up * (1.5 - 0.5 * darkness + moonGlow * nearMoon * 1.5), day.up, frame.sunFactor);
    float3 middle = lerp(night.middle * (3 - 2 * darkness), day.middle * (1 + nearSun * 0.3), frame.sunFactor);
    float3 down = lerp(night.down, day.down, (frame.sunFactor + frame.sunVisibility) * 0.5);

    float rain = rainFactorSquared();
    float toMiddle = pow(squared(1 - max(height, 0)), (1 - nearSun * 0.4) * (1.15 - 0.15 * rain));
    float3 sky = lerp(up, middle, lerp(toMiddle, 1, rain * 0.15));

    float sunset = smoothstep(0, 1, squared(1 - abs(height)));
    sunset *= (0.7 - moonGlow + towardsSun * (0.3 + moonGlow)) * (1 - frame.noonFactor) * frame.sunFactor;
    sky = lerp(sky, sunsetColor() * (1 + towardsSun * 0.3), sunset * (1 - frame.rainFactor));

    float below = smoothstep(0, 1, saturate((0.08 - height) / 0.35));
    float3 scattered = float3(below * below, easeOut(below, 2), easeOut(below, 8));
    sky = lerp(sky, down, lerp(below, scattered, 0.75 - 0.5 * frame.rainFactor));
    return ground ? sky * smoothstep(0, 1, squared(1 + min(height, 0))) : sky;
}

// The glow around the sun or the moon.
float3 celestialGlare(float3 direction)
{
    bool isDay = frame.sunVisibility > 0.5;
    float cosSun = dot(direction, frame.sunDirection);
    if ((isDay ? cosSun : -cosSun) <= 0)
        return 0;

    static const float WIDTH = 0.075;
    float scatter = 3 * (2 - saturate(cosSun * 1000));
    float glare = WIDTH / (1 - (1 - WIDTH) * pow(abs(cosSun), scatter)) - WIDTH;
    glare *= 0.7 * (1 - 0.6 * frame.rainFactor);

    float3 color = lerp(float3(0.114, 0.12, 0.15), float3(1.5, 0.7, 0.3) + float3(0, 0.5, 0.5) * frame.noonFactor,
        frame.sunVisibility);
    if (frame.cameraMedium == MEDIUM_WATER)
        color += 7 * frame.sunVisibility;
    color = lerp(color, luma(color), 0.5 * frame.rainFactor);
    return color * glare * frame.lightStrength;
}

// The sky as it looks from the camera, gamma-encoded and without the discs of sun and moon and the stars.
public float3 skyGamma(float3 direction, bool ground)
{
    if (frame.dimension == DIM_NETHER)
        return frame.netherColor;
    if (frame.dimension == DIM_END)
        return END_SKY;

    float lowness = 1 - squared(max(direction.y, 0));
    float3 sky = clearSky(direction, ground);
    if (frame.cameraMedium == MEDIUM_WATER)
        sky = lerp(sky * 3, waterFogColor(), lowness);
    sky += celestialGlare(direction);
    return max(lerp(sky, caveFogColor(), caveFactor() * lowness), 0);
}

// As it looks, gamma-encoded. `noise` is for what nightGlow has to sample.
public float3 skyWithDisc(float3 direction, float noise = 0.5)
{
    float3 sky = skyGamma(direction, false);
    if (frame.dimension == DIM_END)
        return sky + endStars(direction) + endFlash(direction);
    if (frame.dimension == DIM_NETHER)
        return sky;

    // --- Milestone #8 --- Stars behind the moon, aurora and nebulae before it, as in Complementary.
    Disc disc = celestialDisc(direction);
    return lerp(sky + nightStars(direction), disc.color, disc.opacity) + nightGlow(direction, noise, AURORA_STEPS);
}

// What a reflection shows of it, linear. `discShare` is how much of the discs, the stars and all else that stands out it
// should show. `noise` as in skyWithDisc.
public float3 reflectedSky(float3 direction, float discShare, float noise = 0.5)
{
    float3 sky = skyGamma(direction, true);
    if (discShare <= 0 || frame.dimension == DIM_NETHER)
        return gammaToLinear(sky);
    if (frame.dimension == DIM_END)
        return gammaToLinear(sky + (endStars(direction) + endFlash(direction)) * discShare);

    // --- Milestone #8 ---
    sky += (nightStars(direction) + nightGlow(direction, noise, AURORA_STEPS_REFLECTED)) * discShare;
    Disc disc = celestialDisc(direction);
    return lerp(gammaToLinear(sky), min(gammaToLinear(disc.color), MAX_REFLECTED_DISC), disc.opacity * discShare);
}

// Light over pi from one direction of the sky, linear. On average it is ambientColor, but each part of the sky lends it
// its own color.
public float3 skyLightFrom(float3 direction)
{
    float3 ambient = gammaToLinear(ambientColorFrom(direction));
    if (frame.dimension != DIM_OVERWORLD)
        return ambient;

    SkyGradient day = daySky();
    SkyGradient night = nightSky();
    float3 up = lerp(night.up, day.up, frame.sunFactor);
    float3 middle = lerp(night.middle, day.middle, frame.sunFactor);
    float average = luminance(gammaToLinear(lerp(middle, up, UP_SHARE)));
    float3 directional = gammaToLinear(clearSky(direction, true)) * luminance(ambient) / max(average, 1e-4);
    return lerp(ambient, directional, DIRECTIONALITY);
}

// Light from the half of the sky that a surface faces, without tracing what hides it. Two directions 45 degrees to
// either side of its normal stand for all of them.
public float3 skyAmbient(float3 normal)
{
    if (frame.dimension != DIM_OVERWORLD)
        return skyLightFrom(normal);

    float3 tangent = mul(basisAround(normal), float3(1, 0, 0));
    return 0.5 * (skyLightFrom(normalize(normal + tangent)) + skyLightFrom(normalize(normal - tangent)));
}
