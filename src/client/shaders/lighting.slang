// Light on a surface from each source, over pi, as it is before it meets the surface's color. Sky and block light come
// from vanilla's light levels here, for wherever the ray-traced ones don't reach.
module lighting;
import atmosphere;
import frame;
import sky;

// Blocks until the Nether's haze has swallowed most of what is behind it.
static const float HAZE_DISTANCE = 40;

// Light of the sun, the moon or the End on a surface that faces frame.lightDirection.
public float3 directRadiance()
{
    return celestialLight() * frame.sunIntensity;
}

// The share of it that a surface gets. The End's light comes from a whole sky full of beams, so it reaches around edges.
public float directCosine(float3 normal)
{
    float cosLight = dot(normal, frame.lightDirection);
    if (frame.dimension == DIM_END)
        return easeOut(saturate((cosLight + 0.4) * 0.714), 8);
    return max(cosLight, 0);
}

// What even the darkest places get, so that they aren't pitch black.
public float3 minLight(float skyLight)
{
    if (frame.dimension == DIM_END)
        return 0;

    float3 light = (0.005625 + frame.screenBrightness * 0.043) * float3(0.45, 0.475, 0.6) * (1 - skyLight);
    return pow(light, 1.1);
}

// Whether a ray that hits nothing has found the sky. Underground it has only found a chunk that isn't loaded.
public bool seesSky(float skyLight)
{
    return frame.dimension == DIM_NETHER || skyLight > 0;
}

// Light from the sky on a surface, without any rays. The Nether's haze is everywhere.
public float3 ambientIllumination(float3 normal, float skyLight)
{
    float openness = frame.dimension == DIM_NETHER ? 1 : skyLight * skyLight;
    return openness > 0 ? skyAmbient(normal) * openness * frame.ambientIntensity : 0;
}

// The Nether's haze glows in front of whatever a ray reaches, so nearby surfaces shade each other softly.
public float3 throughHaze(float3 radiance, float3 direction, float distance)
{
    if (frame.dimension != DIM_NETHER)
        return radiance;

    float visibility = exp(-distance / HAZE_DISTANCE);
    return lerp(skyLightFrom(direction) * frame.ambientIntensity, radiance, visibility);
}

public float3 blockIllumination(float blockLight)
{
    return float3(1.0, 0.62, 0.32) * 0.8 * frame.blockLightIntensity * pow(blockLight, 3);
}

// All of them at once, for surfaces without any rays of their own.
public float3 illumination(float3 normal, float skyLight, float blockLight, float lightVisibility)
{
    return directRadiance() * directCosine(normal) * lightVisibility
        + ambientIllumination(normal, skyLight) + blockIllumination(blockLight) + minLight(skyLight);
}
