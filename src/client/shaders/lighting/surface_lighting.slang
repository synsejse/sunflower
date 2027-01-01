// Light on a surface from each source, over pi, as it is before it meets the surface's color. Sky and block light come
// from vanilla's light levels here, for wherever the ray-traced ones don't reach.
module surface_lighting;
import common.color;
import common.frame;
import common.visible_surface;
import material.brdf;
import sky.atmosphere;
import sky.sky;

// Blocks until the Nether's haze has swallowed most of what is behind it.
static const float HAZE_DISTANCE = 40;
// The disc of the sun makes highlights at least this wide.
static const float SUN_ALPHA = 0.004;

// Light of the sun, the moon or the End on a surface that faces frame.lightDirection.
public float3 directRadiance()
{
    return celestialLight() * frame.sunIntensity;
}

// The share of it that a surface gets.
public float directCosine(float3 normal)
{
    return max(dot(normal, frame.lightDirection), 0);
}

// Light of the sun, the moon or the End as a mirror that is as rough as the surface shows it, besides what reflection
// rays show of the disc.
public float3 sunHighlight(VisibleSurface surface)
{
    // The End's light has no disc.
    float share = frame.dimension == Dimension::Overworld ? 1 - mirrorShare(surface.roughness) : 1;
    float roughness = sqrt(surface.roughness * surface.roughness + SUN_ALPHA);
    return directRadiance() * share
        * specularResponse(surface.normal, surface.view, frame.lightDirection, roughness);
}

// Of the light under the End's sky, what its caves get. Whoever comes through a portal starts in one.
static const float END_CAVE_LIGHT = 0.25;

// What even the darkest places get, so that they aren't pitch black.
public float3 minLight(float skyLight)
{
    if (frame.dimension == Dimension::End)
        return END_CAVE_LIGHT * skyPalette.linearAmbient * (1 - skyLight);

    // It would brighten the night under the open sky. By day it is nothing there, but vanilla's sky light also falls
    // down deep shafts undimmed, and these would be darker than closed rooms without it.
    float nightSky = skyLight * (1 - frame.sunVisibility);
    float3 light = (0.005625 + frame.screenBrightness * 0.043) * float3(0.45, 0.475, 0.6) * (1 - nightSky);
    // Seen from the open, a room without lamps is as dark as the night. Inside, eyes are used to it.
    return pow(light, 1.1) * lerp(1, gammaToLinear(skyPalette.nightLight), frame.cameraSkyLight);
}

// How much of light that comes from nowhere each side of a block takes, as with vanilla's CardinalLighting. If all were
// as bright, one couldn't see the corners of a dark room.
public float sourcelessShare(float3 normal)
{
    float vertical = frame.dimension == Dimension::Nether ? 0.9 : normal.y > 0 ? 1 : 0.5;
    return dot(normal * normal, float3(0.6, vertical, 0.8));
}

// Whether a ray that hits nothing has found the sky. Underground it has only found a chunk that isn't loaded.
public bool seesSky(float skyLight)
{
    return frame.dimension == Dimension::Nether || skyLight > 0;
}

// Light from the sky on a surface, without any rays. The Nether's haze is everywhere.
public float3 ambientIllumination(float3 normal, float skyLight)
{
    float openness = frame.dimension == Dimension::Nether ? 1 : skyLight * skyLight;
    return openness > 0 ? skyAmbient(normal) * openness * frame.ambientIntensity : 0;
}

public float hazeTransmittance(float distance)
{
    return frame.dimension == Dimension::Nether ? exp(-distance / HAZE_DISTANCE) : 1;
}

// The Nether's haze glows in front of whatever a ray reaches, so nearby surfaces shade each other softly.
public float3 throughHaze(float3 radiance, float3 direction, float distance)
{
    float transmittance = hazeTransmittance(distance);
    return transmittance < 1
        ? lerp(skyLightFrom(direction) * frame.ambientIntensity, radiance, transmittance)
        : radiance;
}

// How much of the light of lamps shows on a surface that gives off light itself, linear as its color. The light of a
// torch comes from within its flame, which would turn white if it got that on top of its glow.
public float shareBesideGlow(float3 emission, float3 albedo)
{
    return saturate(1 - max3(emission.r, emission.g, emission.b) / max(max3(albedo.r, albedo.g, albedo.b), 1e-4));
}

public float3 blockIllumination(float blockLight)
{
    return float3(1.0, 0.62, 0.32) * 0.8 * frame.blockLightIntensity * pow(blockLight, 3);
}

// What night vision adds to light that already holds minLight, as it raises the least light that anything gets.
public float3 nightVisionLift(float skyLight)
{
    return max(frame.nightVision - minLight(skyLight), 0);
}

// What a surface without any rays of its own gets besides the light from frame.lightDirection.
public float3 illumination(float3 normal, float skyLight, float blockLight)
{
    return ambientIllumination(normal, skyLight) + blockIllumination(blockLight)
        + minLight(skyLight) * sourcelessShare(normal);
}
