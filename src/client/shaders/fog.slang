// What lies between the camera and a surface and looks the same whatever shades it: the darkness of caves, haze, the
// edge of the loaded world, and whatever the camera is submerged in. Nothing here marches along a ray. All colors are
// gamma-encoded, and so is what the fog covers.
module fog;
import atmosphere;
import frame;
import sky;

// The Overworld's air is thickest up to HAZE_LEVEL and thins out over the blocks above. The End's does so elsewhere.
static const float HAZE_LEVEL = 62.9;
static const float HAZE_FADE_BLOCKS = 60;
static const float END_HAZE_LEVEL = 55.1;
static const float END_HAZE_FADE_BLOCKS = 30;
static const float HAZE_STRENGTH = 0.85;
static const float NETHER_MAX_BORDER = 256;
static const float WATER_BLOCKS = 48;

public struct Fog
{
    // What it adds itself.
    public float3 light;
    // The share of what is behind that comes through.
    public float transmittance;

    // Puts more of it in front of what is already there.
    [mutating]
    void cover(float3 color, float opacity)
    {
        light = lerp(light, color, opacity);
        transmittance *= 1 - opacity;
    }
};

// How thick the air is at a height, 1 at most.
float hazeAt(float height)
{
    bool isEnd = frame.dimension == DIM_END;
    float above = height - (isEnd ? END_HAZE_LEVEL : HAZE_LEVEL);
    return squared(1 - saturate(above / (isEnd ? END_HAZE_FADE_BLOCKS : HAZE_FADE_BLOCKS)));
}

float3 hazeColor(float haze, float3 direction)
{
    if (frame.dimension == DIM_END)
        return END_SKY * 1.5;

    float cosSun = dot(direction, frame.sunDirection);
    float daylight = pow(1 - frame.nightFactor, 4 - cosSun - 2.5 * squared(frame.sunVisibility));
    float nightGain = 2.5 - 0.625 * max(squared(squared(haze)), frame.rainFactor);
    return lerp(nightSky().up * nightGain * (1 - daylight), daySky().down * (0.9 + 0.3 * frame.noonFactor), daylight);
}

float hazeOpacity(float haze, float distance)
{
    float rain = rainFactorSquared();
    float opacity = 1 - exp(-pow(distance * (0.001 - 0.0007 * frame.rainFactor), 2 - rain) * distance
        * min(192 / frame.renderDistanceBlocks, 1));
    opacity *= HAZE_STRENGTH - 0.15 * (1 - frame.rainFactor);
    float thickness = haze * 0.9 + 0.1;
    if (frame.dimension == DIM_END)
        return opacity * 0.5 * thickness;

    float cameraHaze = hazeAt(frame.cameraWorldPosition.y + 0.25 * HAZE_FADE_BLOCKS);
    thickness = lerp(thickness, 1, 0.8 * cameraHaze) * (1 - 0.5 * cameraHaze * (1 - frame.rainFactor));
    if (frame.cameraMedium != MEDIUM_WATER)
    {
        // Snowstorms and sandstorms.
        float density = (4 + 2 * frame.inDry) * (0.5 + 0.5 * frame.sunVisibility);
        float storm = squared(1 - exp(-distance * density / 100));
        opacity = lerp(opacity, storm / thickness, 0.8 * frame.rainFactor * max(frame.inSnowy, frame.inDry));
    }
    opacity *= (0.2 + 0.8 * easeOut(frame.cameraSkyLight, 4)) * (1 - caveFactor());
    return saturate(opacity * thickness);
}

// How much of the world's edge has vanished at this offset from the camera, most of it just before the last chunks end.
public float borderOpacity(float3 offset)
{
    float distance = max(length(offset.xz), abs(offset.y));
    float share = distance / frame.renderDistanceBlocks;
    switch (frame.dimension)
    {
    case DIM_NETHER:
        // Thick smoke, which caves are full of from the start.
        return saturate(distance / min(frame.renderDistanceBlocks, NETHER_MAX_BORDER));
    case DIM_END:
        return 1 - exp(-3 * pow(share, 4));
    default:
        return 1 - exp(-3 * pow(share, 16));
    }
}

void addWorldFog(inout Fog fog, float3 direction, float distance)
{
    if (frame.dimension == DIM_OVERWORLD)
        fog.cover(caveFogColor(), caveFactor() * (0.9 - 0.9 * exp(-distance * 0.015)));
    if (frame.dimension != DIM_NETHER)
    {
        float haze = hazeAt(frame.cameraWorldPosition.y + frame.eye.y + direction.y * distance);
        fog.cover(hazeColor(haze, direction), hazeOpacity(haze, distance));
    }

    float border = borderOpacity(direction * distance);
    if (border > 1e-3)
        fog.cover(skyGamma(direction, false), border);
}

// Snow and sand in the air hide the sky too.
public void addStormHaze(inout Fog fog, float3 direction, float distance, bool isSky)
{
    float storm = 0.5 * frame.rainFactor * max(frame.inSnowy, frame.inDry);
    if (frame.dimension != DIM_OVERWORLD || frame.cameraMedium == MEDIUM_WATER || storm <= 0)
        return;

    float haze = hazeAt(frame.cameraWorldPosition.y + direction.y * distance);
    float skyShare = isSky ? 1 : borderOpacity(direction * distance);
    fog.cover(hazeColor(haze, direction), storm * easeOut(skyShare, 2));
}

void addMediumFog(inout Fog fog, float distance)
{
    switch (frame.cameraMedium)
    {
    case MEDIUM_WATER:
        fog.cover(waterFogColor(), 1 - exp(-squared(distance / WATER_BLOCKS)));
        break;
    case MEDIUM_LAVA:
        fog.cover(frame.vanillaFogColor * 5,
            saturate(1 - exp(-(distance * 3 - frame.lavaFogStart) * frame.lavaFogScale)));
        break;
    case MEDIUM_POWDER_SNOW:
        fog.cover(frame.vanillaFogColor, 1 - exp(-distance * distance));
        break;
    default:
        break;
    }
}

// All fog on the way along a camera ray to a surface.
public Fog fogAlong(float3 direction, float distance)
{
    Fog fog = { 0, 1 };
    if (frame.fog != 0)
    {
        addWorldFog(fog, direction, distance);
        addMediumFog(fog, distance);
        addStormHaze(fog, direction, distance, false);
    }

    // Effects of the game rather than a matter of looks, so no setting turns them off.
    fog.cover(0, 1 - exp(-squared(distance * 0.3 * frame.blindness)));
    fog.cover(0, 1 - exp(-pow(distance * 0.075 * frame.darkness, 4)));
    return fog;
}

// The same to the sky, which has its own haze already. `throughSurface` tells whether water or glass is on the way.
public Fog fogBeforeSky(float3 direction, float distance, bool throughSurface)
{
    Fog fog = { 0, 1 };
    if (frame.fog != 0)
    {
        // Looking up out of the water, the sky shows its color instead.
        if (frame.cameraMedium != MEDIUM_WATER || !throughSurface)
            addMediumFog(fog, distance);
        addStormHaze(fog, direction, distance, true);
    }
    fog.cover(0, blindnessOrDarkness());
    return fog;
}
