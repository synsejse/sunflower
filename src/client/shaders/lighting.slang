module lighting;
import color;
import frame;
import sky;

// Light on a surface. Sky and block light come from vanilla's light levels, only the sun is traced.
public float3 illumination(float3 normal, float skyLight, float blockLight, float sunVisibility)
{
    float3 sun = sunLight(frame.sunDirection) * frame.sunStrength * frame.sunIntensity
        * max(dot(normal, frame.sunDirection), 0) * sunVisibility;
    float3 ambient = (frame.hasSky != 0
        ? skyAmbient(normal, frame.sunDirection) * skyLight * skyLight
        : srgbToLinear(frame.fogColor) * 0.5 + 0.03) * frame.ambientIntensity;
    float3 block = float3(1.0, 0.62, 0.32) * 0.8 * frame.blockLightIntensity * pow(blockLight, 3);
    return sun + ambient + block + 0.004;
}
