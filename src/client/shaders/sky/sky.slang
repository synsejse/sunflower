// The sky of each dimension, as it looks and as it lights the world.
module sky;
import common.color;
import common.frame;
import common.math;
import common.noise;
import sky.atmosphere;
import sky.celestial;
import sky.end_mirrors;
import sky.night_sky;

// Brighter discs than this would leave sparks in reflections that nothing smooths out.
static const float MAX_REFLECTED_DISC = 12;
// Fraction of sky light that depends on direction. The ambient split comes from Complementary Shaders.
static const float DIRECTIONALITY = 0.5;
// How much more of the light of the End's sky and the Nether's haze comes from north and south than from east and west.
// If they were as bright all around, one couldn't see the steps of a cliff. Vanilla shades the sides of blocks like
// that.
static const float SIDE_CONTRAST = 0.7;

// The Overworld's sky without any light source or fog in it. Darker below the horizon if there is `ground`.
float3 clearSky(float3 direction, bool ground)
{
    SkyGradient day = skyPalette.day;
    SkyGradient night = skyPalette.night;
    float height = direction.y;
    float cosSun = dot(direction, frame.sunDirection);
    float towardsSun = pow2(max(cosSun, 0));
    float nearSun = pow2(towardsSun);
    float nearMoon = pow4(max(-cosSun, 0));
    float darkness = easeOut(frame.nightFactor, 4);
    float moonGlow = easeOut(darkness, 4) * 0.4;

    float3 up = lerp(night.up * (1.5 - 0.5 * darkness + moonGlow * nearMoon * 1.5), day.up, frame.sunFactor);
    float3 middle = lerp(night.middle * (3 - 2 * darkness), day.middle * (1 + nearSun * 0.3), frame.sunFactor);
    float3 down = lerp(night.down, day.down, (frame.sunFactor + frame.sunVisibility) * 0.5);

    float rain = pow2(frame.rainFactor);
    float toMiddle = pow(pow2(1 - max(height, 0)), (1 - nearSun * 0.4) * (1.15 - 0.15 * rain));
    float3 sky = lerp(up, middle, lerp(toMiddle, 1, rain * 0.15));

    float sunset = smoothstep(0, 1, pow2(1 - abs(height)));
    sunset *= (0.7 - moonGlow + towardsSun * (0.3 + moonGlow)) * (1 - frame.noonFactor) * frame.sunFactor;
    sunset *= lerp(1, towardsSun * saturate(1 - 4 * abs(height)), skyPalette.horizonFocus);
    sky = lerp(sky, skyPalette.sunset * (1 + towardsSun * 0.3), sunset * (1 - frame.rainFactor));

    float below = smoothstep(0, 1, saturate((0.08 - height) / 0.35));
    float3 scattered = float3(below * below, easeOut(below, 2), easeOut(below, 8));
    sky = lerp(sky, down, lerp(below, scattered, 0.75 - 0.5 * frame.rainFactor));
    return ground ? sky * smoothstep(0, 1, pow2(1 + min(height, 0))) : sky;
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
    if (frame.cameraMedium == Medium::Water)
        color += 7 * frame.sunVisibility;
    color = lerp(color, luma(color), 0.5 * frame.rainFactor);
    // As Atmosphere.java works out frame.lightStrength, which may be that of lightning.
    return color * glare * pow4(2 * frame.sunVisibility - 1);
}

// The glow of lightning in the haze around the bolt.
float3 lightningGlare(float3 direction)
{
    static const float STRENGTH = 0.35;
    float towardsBolt = max(dot(direction, normalize(frame.lightningOffset)), 0);
    return lightningInClouds(0) * (STRENGTH * pow4(towardsBolt));
}

// The sky as it looks from the camera, gamma-encoded and without the discs of sun and moon and the stars.
public float3 skyGamma(float3 direction, bool ground)
{
    if (frame.dimension == Dimension::Nether)
        return frame.biomeColor * skyInStorm();
    if (frame.dimension == Dimension::End)
        return endSky() * skyInStorm();

    float lowness = 1 - pow2(max(direction.y, 0));
    float3 sky = clearSky(direction, ground);
    if (frame.cameraMedium == Medium::Water)
        sky = lerp(sky * 3, skyPalette.waterFog, lowness);
    sky += celestialGlare(direction);
    if (frame.lightningFlash > 0)
        sky += lightningGlare(direction);
    return max(lerp(sky, skyPalette.caveFog, skyPalette.caveShare * lowness), 0);
}

// As it looks, gamma-encoded. `aurora` is that of night_sky.slang.
public float3 skyWithDisc(float3 direction, float3 aurora)
{
    float3 sky = skyGamma(direction, false);
    if (frame.dimension == Dimension::End)
        return sky + endStars(direction, frame.pixelSpread) + endFlash(direction);
    if (frame.dimension == Dimension::Nether)
        return sky;

    // Stars lie behind the moon, aurora and nebulae in front of it.
    Disc disc = celestialDisc(direction);
    return lerp(sky + nightStars(direction, frame.pixelSpread), disc.color, disc.opacity) + aurora
        + nightNebula(direction, frame.pixelSpread);
}

// What a reflection shows of it, linear. `discShare` is how much of the discs, the stars and all else that stands out
// it should show. `spread` is how wide a part of the sky a pixel mirrors, `noise` as for auroraBorealis.
public float3 reflectedSky(float3 direction, float discShare, float spread, float noise)
{
    float3 sky = skyGamma(direction, true);
    if (frame.dimension == Dimension::End)
    {
        float3 seen = frame.has(Kept::ModSky) ? modSkyAroundCamera(direction) : sky + endStars(direction, spread);
        float3 beams = frame.has(Feature::VolumetricLight) ? beamsAroundCamera(direction) : 0;
        return gammaToLinear(lerp(sky, seen, discShare) + endFlash(direction) * discShare) + beams;
    }
    if (discShare <= 0 || frame.dimension == Dimension::Nether)
        return gammaToLinear(sky);

    sky += (nightStars(direction, spread) + auroraBorealis(direction, noise, AURORA_STEPS_REFLECTED)
        + nightNebula(direction, spread)) * discShare;
    Disc disc = celestialDisc(direction);
    return lerp(gammaToLinear(sky), min(gammaToLinear(disc.color), MAX_REFLECTED_DISC), disc.opacity * discShare);
}

// Light over pi from one direction of the sky, linear. On average it is ambientColor, but each part of the sky lends it
// its own color.
public float3 skyLightFrom(float3 direction)
{
    float3 ambient = gammaToLinear(ambientColorFrom(direction));
    if (frame.dimension != Dimension::Overworld)
        return ambient * (1 + SIDE_CONTRAST * (pow2(direction.z) - pow2(direction.x)));

    float3 directional = gammaToLinear(clearSky(direction, true)) * luminance(ambient)
        / max(skyPalette.averageLuminance, 1e-4);
    return lerp(ambient, directional, DIRECTIONALITY);
}

// Light from the half of the sky that a surface faces, without tracing what hides it. Two directions 45 degrees to
// either side of its normal stand for all of them.
public float3 skyAmbient(float3 normal)
{
    if (frame.dimension != Dimension::Overworld)
    {
        // A side gets light from so many directions that it takes a quarter of the difference between them.
        float contrast = 0.25 * SIDE_CONTRAST;
        return gammaToLinear(ambientColorFrom(normal)) * (1 + contrast * (pow2(normal.z) - pow2(normal.x)));
    }

    float3 tangent = mul(basisAround(normal), float3(1, 0, 0));
    return 0.5 * (skyLightFrom(normalize(normal + tangent)) + skyLightFrom(normalize(normal - tangent)));
}
