// The light already traced for a camera hit, shared by the cache update and short diffuse bounces.
module visible_light;
import common.frame;
import common.visible_surface;
import foliage.foliage;
import lighting.emissive.light_grid;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] public Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;

public float3 visibleDirectLight(uint2 pixel, VisibleSurface surface, out float3 sunlight)
{
    sunlight = sunlightOn(surface.foliage, surface.normal, length(surface.position))
        * tracedSunVisibility(sunShadowImage[pixel]);
    float3 direct = sunlight + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (frame.has(Feature::EmissiveLights))
        direct += emissiveDiffuseImage[pixel].rgb;
    return direct;
}
