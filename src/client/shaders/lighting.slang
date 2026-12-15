// Light on a surface from each source, over pi, as it is before it meets the surface's color. Sky and block light come
// from vanilla's light levels here, for wherever the ray-traced ones don't reach.
module lighting;
import color;
import frame;
import sky;

// What the darkest places still get, so that they aren't pitch black.
public static const float MIN_LIGHT = 0.004;

// A surface that faces the sun, whose direction is its light's only one.
public float3 sunRadiance()
{
    return sunLight(frame.sunDirection) * frame.sunStrength * frame.sunIntensity;
}

// From a direction in which there is no surface. Without a sky there is only fog.
public float3 ambientRadiance(float3 direction)
{
    float3 ambient = frame.hasSky != 0
        ? skyAmbient(direction, frame.sunDirection)
        : srgbToLinear(frame.fogColor) * 0.5 + 0.03;
    return ambient * frame.ambientIntensity;
}

public float3 ambientIllumination(float3 normal, float skyLight)
{
    return ambientRadiance(normal) * (frame.hasSky != 0 ? skyLight * skyLight : 1);
}

public float3 blockIllumination(float blockLight)
{
    return float3(1.0, 0.62, 0.32) * 0.8 * frame.blockLightIntensity * pow(blockLight, 3);
}

// All of them at once, for surfaces without any rays of their own.
public float3 illumination(float3 normal, float skyLight, float blockLight, float sunVisibility)
{
    return sunRadiance() * max(dot(normal, frame.sunDirection), 0) * sunVisibility
        + ambientIllumination(normal, skyLight) + blockIllumination(blockLight) + MIN_LIGHT;
}
