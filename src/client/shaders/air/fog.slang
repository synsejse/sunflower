// What lies between the camera and a surface and looks the same whatever shades it: the darkness of caves, haze, the
// edge of the loaded world, and whatever the camera is submerged in. Nothing here marches along a ray. All colors are
// gamma-encoded, and so is what the fog covers.
module fog;
import air.air_layer;
import common.frame;
import common.math;
import sky.atmosphere;
import sky.sky;

// What water takes out of everything that is seen through it.
public static const float3 UNDERWATER_TINT = float3(0.80, 0.87, 0.97);

// The Overworld's air is thickest up to HAZE_LEVEL and thins out over the blocks above. The End's does so elsewhere.
static const float HAZE_LEVEL = 62.9;
static const float HAZE_FADE_BLOCKS = 60;
static const float END_HAZE_LEVEL = 55.1;
static const float END_HAZE_FADE_BLOCKS = 30;
static const float HAZE_STRENGTH = 0.85;
// How high above the camera the fog of a biome ends, and how far below it in the End, where nothing is under the
// islands.
static const float BIOME_FOG_BLOCKS = 60;
static const float NETHER_MAX_BORDER = 256;
static const float WATER_BLOCKS = 48;
static const float LIGHT_FOG_STRENGTH = 0.65;

// How thick the air is at a height, 1 at most.
float hazeAt(float height)
{
    bool isEnd = frame.dimension == Dimension::End;
    float above = height - (isEnd ? END_HAZE_LEVEL : HAZE_LEVEL);
    return pow2(1 - saturate(above / (isEnd ? END_HAZE_FADE_BLOCKS : HAZE_FADE_BLOCKS)));
}

float3 hazeColor(float haze, float3 direction)
{
    if (frame.dimension == Dimension::End)
        return endSky() * skyInStorm() * 1.5;

    float cosSun = dot(direction, frame.sunDirection);
    float daylight = pow(1 - frame.nightFactor, 4 - cosSun - 2.5 * pow2(frame.sunVisibility));
    float nightGain = 2.5 - 0.625 * max(pow4(haze), frame.rainFactor);
    float3 night = skyPalette.night.up * frame.biomeColor * nightGain * (1 - daylight);
    return lerp(night, skyPalette.day.down * (0.9 + 0.3 * frame.noonFactor), daylight);
}

float hazeOpacity(float haze, float distance)
{
    float rain = pow2(frame.rainFactor);
    float opacity = 1 - exp(-pow(distance * (0.001 - 0.0007 * frame.rainFactor), 2 - rain) * distance
        * min(192 / frame.renderDistanceBlocks, 1));
    opacity *= HAZE_STRENGTH - 0.15 * (1 - frame.rainFactor);
    float thickness = haze * 0.9 + 0.1;
    if (frame.dimension == Dimension::End)
        return opacity * 0.5 * thickness;

    float cameraHaze = hazeAt(frame.cameraWorldPosition.y + 0.25 * HAZE_FADE_BLOCKS);
    thickness = lerp(thickness, 1, 0.8 * cameraHaze) * (1 - 0.5 * cameraHaze * (1 - frame.rainFactor));
    if (frame.cameraMedium != Medium::Water)
    {
        // Snowstorms and sandstorms.
        float density = (4 + 2 * frame.inDry) * (0.5 + 0.5 * frame.sunVisibility);
        float storm = pow2(1 - exp(-distance * density / 100));
        opacity = lerp(opacity, storm / thickness, 0.8 * frame.rainFactor * max(frame.inSnowy, frame.inDry));
    }
    opacity *= (0.2 + 0.8 * easeOut(frame.cameraSkyLight, 4)) * (1 - skyPalette.caveShare);
    return saturate(opacity * thickness);
}

// How much of the world's edge has vanished at this offset from the camera, most of it just before the last chunks end.
public float borderOpacity(float3 offset)
{
    float distance = max(length(offset.xz), abs(offset.y));
    float share = distance / frame.renderDistanceBlocks;
    switch (frame.dimension)
    {
    case Dimension::Nether:
        // Thick smoke, which caves are full of from the start.
        return saturate(distance / min(frame.renderDistanceBlocks, NETHER_MAX_BORDER));
    case Dimension::End:
        return 1 - exp(-3 * pow4(share));
    default:
        return 1 - exp(-3 * pow(share, 16));
    }
}

// `sky` is what the world's edge vanishes in, if that isn't Sunflower's own.
void addWorldFog(inout AirLayer fog, float3 direction, float distance, float3 offset, Optional<float3> sky = none)
{
    if (frame.dimension == Dimension::Overworld)
        fog.cover(skyPalette.caveFog, skyPalette.caveShare * (0.9 - 0.9 * exp(-distance * 0.015)));
    if (frame.dimension != Dimension::Nether)
    {
        float haze = hazeAt(frame.cameraWorldPosition.y + frame.eye.y + offset.y);
        fog.cover(hazeColor(haze, direction), hazeOpacity(haze, distance));
    }

    float border = borderOpacity(offset);
    if (border > 1e-3)
        fog.cover(sky.hasValue ? sky.value : skyGamma(direction, false), border);
}

// Haze that hides the sky too, in front of all other: the fog that some biomes have, and snow and sand in the air. See
// addWorldFog for `sky`, which this doesn't darken.
public void addSkyHaze(inout AirLayer fog, float3 direction, float distance, bool isSky, float3 start = 0,
    Optional<float3> sky = none)
{
    if (frame.dimension == Dimension::Nether || frame.cameraMedium != Medium::Air)
        return;

    bool isEnd = frame.dimension == Dimension::End;
    float height = frame.cameraWorldPosition.y + start.y;
    if (frame.biomeFogDensity > 0)
    {
        float rise = isEnd ? abs(direction.y) : direction.y;
        float way = min(min(distance, frame.renderDistanceBlocks), BIOME_FOG_BLOCKS / max(rise, 1e-3));
        float opacity = 1 - exp(-2 * pow2(way * frame.biomeFogDensity));
        float openAir = isEnd ? 1 : frame.cameraSkyLight * (1 - skyPalette.caveShare);
        float3 color = hazeColor(hazeAt(height + direction.y * way), direction);
        fog.cover(sky.hasValue ? max(color, sky.value) : color, opacity * openAir);
    }
    if (isEnd)
        return;

    float storm = 0.5 * frame.rainFactor * max(frame.inSnowy, frame.inDry);
    if (storm > 0)
    {
        float skyShare = isSky ? 1 : borderOpacity(start + direction * distance);
        fog.cover(hazeColor(hazeAt(height + direction.y * distance), direction), storm * easeOut(skyShare, 2));
    }
}

float vanillaFogOpacity(float distance)
{
    return saturate((distance - frame.environmentalFogStart) * frame.environmentalFogScale);
}

float mediumOpacity(float distance)
{
    switch (frame.cameraMedium)
    {
    case Medium::Water:
        return 1 - exp(-pow2(distance / WATER_BLOCKS));
    case Medium::Lava:
        return saturate(1 - exp(-(distance * 3 - frame.environmentalFogStart) * frame.environmentalFogScale));
    case Medium::PowderSnow:
        return 1 - exp(-distance * distance);
    case Medium::OtherFluid:
        return vanillaFogOpacity(distance);
    default:
        return 0;
    }
}

float3 mediumFogColor()
{
    return frame.cameraMedium == Medium::Water ? skyPalette.waterFog
        : frame.cameraMedium == Medium::Lava ? frame.vanillaFogColor * 5
        : frame.vanillaFogColor;
}

// Vanilla clamps the atmospheric fog range for boss encounters. Blindness and darkness take precedence.
public float bossFogOpacity(float distance)
{
    return frame.bossFog == 0 ? 0 : vanillaFogOpacity(distance);
}

// Vanilla's fog in the End is nearly black, and the faintest glow around a lamp would turn that brown.
public float3 bossFogColor()
{
    return frame.dimension == Dimension::End ? endSky() * skyInStorm() : frame.vanillaFogColor;
}

// How much more the whole way hides than its first part does, of what that part lets through.
float opacityBeyond(float first, float whole)
{
    return saturate((whole - first) / max(1 - first, 1e-4));
}

// Only the leg beyond the mirror. The camera leg already accounts for impaired vision. The fog of what the camera is in
// and that of bosses get denser with the whole distance from the camera, so that leg's layer doesn't split them off.
// See addWorldFog for `sky`.
public AirLayer reflectedFog(float3 origin, float3 direction, float distance, bool isSky, Optional<float3> sky = none)
{
    float cameraLeg = length(origin - frame.eye);
    AirLayer fog = AirLayer();
    if (frame.has(Feature::Fog))
    {
        float3 start = origin - frame.eye;
        if (!isSky)
            addWorldFog(fog, direction, distance, start + direction * distance, sky);
        // A way up to the sky leaves the water.
        if (!isSky || direction.y < 0)
            fog.cover(mediumFogColor(),
                opacityBeyond(mediumOpacity(cameraLeg), mediumOpacity(cameraLeg + distance)));
        addSkyHaze(fog, direction, distance, isSky, start, sky);
    }
    fog.cover(bossFogColor(), opacityBeyond(bossFogOpacity(cameraLeg), bossFogOpacity(cameraLeg + distance)));
    return fog;
}

// The share that blindness and the Warden's darkness leave of what is this far away.
public float sightAt(float distance)
{
    return exp(-pow2(distance * 0.3 * frame.blindness) - pow4(distance * 0.075 * frame.darkness));
}

// All fog on the way along a camera ray to a surface. See addWorldFog for `sky`.
public AirLayer fogAlong(float3 direction, float distance, Optional<float3> sky = none)
{
    AirLayer fog = AirLayer();
    if (frame.has(Feature::Fog))
    {
        addWorldFog(fog, direction, distance, direction * distance, sky);
        fog.cover(mediumFogColor(), mediumOpacity(distance));
        addSkyHaze(fog, direction, distance, false, 0, sky);
    }

    // Effects of the game rather than a matter of looks, so no setting turns them off.
    fog.cover(bossFogColor(), bossFogOpacity(distance));
    fog.cover(0, 1 - sightAt(distance));
    return fog;
}

// The same to the sky, which has its own haze already. `throughSurface` tells whether water or glass is on the way.
public AirLayer fogBeforeSky(float3 direction, float distance, bool throughSurface, Optional<float3> sky = none)
{
    AirLayer fog = AirLayer();
    if (frame.has(Feature::Fog))
    {
        // Looking up out of the water, the sky shows its color instead.
        if (frame.cameraMedium != Medium::Water || !throughSurface)
            fog.cover(mediumFogColor(), mediumOpacity(distance));
        addSkyHaze(fog, direction, distance, true, 0, sky);
    }
    fog.cover(bossFogColor(), bossFogOpacity(distance));
    fog.cover(0, blindnessOrDarkness());
    return fog;
}

// Daylight outshines the glow around lights.
public float lightFogStrength()
{
    float strength = LIGHT_FOG_STRENGTH * frame.volumetricIntensity;
    if (frame.dimension == Dimension::Overworld)
        strength *= 0.2 + 0.6 * (1 - frame.cameraSkyLight * frame.sunFactor * (1 - frame.rainFactor));
    return strength;
}

// What the glow of the air around emissive blocks adds to what is behind it.
public float3 shownLightFog(float3 lightFog)
{
    return lightFog * lightFogStrength() * 0.5;
}

// What a camera in water sees of a color, however near it is.
public float3 seenFromWater(float3 color)
{
    return color * UNDERWATER_TINT * 0.85;
}
