// What a lit surface shows once all the light on it is known. composite_pass.slang takes that light from the images of
// the passes before it, hand_pass.slang from the light at the camera.
module lit_surface;
import common.color;
import common.frame;
import common.visible_surface;
import foliage.foliage;
import lighting.emissive.light_grid;
import lighting.surface_lighting;
import material.brdf;

// The disc of the sun makes highlights at least this wide.
static const float SUN_ALPHA = 0.004;

// The light that rays have found for a surface.
public struct FoundLight
{
    // The share of the light from frame.lightDirection that arrives.
    public float3 sunVisibility;
    // Everything else that the surface reflects evenly, over pi.
    public float3 diffuse;
    // What it mirrors. Only read with Feature.SpecularReflections or Feature.EmissiveLights.
    public float3 reflection;
};

float3 sunlightReaching(VisibleSurface surface, FoundLight light)
{
    return sunlightOn(surface.foliage, surface.normal, length(surface.position)) * light.sunVisibility;
}

// All other light on a surface, over pi. `foundShare` is how much of FoundLight.diffuse it takes.
float3 lightAround(VisibleSurface surface, FoundLight light, float foundShare)
{
    float3 around = max(minLight(surface.skyLight), frame.nightVision)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (!frame.has(Feature::DiffuseGi))
        around += ambientIllumination(surface.normal, surface.skyLight);
    return around + light.diffuse * foundShare;
}

public float3 evenLightOn(VisibleSurface surface, FoundLight light)
{
    return sunlightReaching(surface, light) + lightAround(surface, light, 1);
}

// The sun, the moon or the End's light as a surface mirrors it.
float3 sunHighlight(VisibleSurface surface, FoundLight light)
{
    // The End's light has no disc that reflection rays could show.
    float share = frame.dimension == Dimension::Overworld ? 1 - mirrorShare(surface.roughness) : 1;
    float roughness = sqrt(surface.roughness * surface.roughness + SUN_ALPHA);
    return directRadiance() * light.sunVisibility * share
        * specularResponse(surface.normal, surface.view, frame.lightDirection, roughness);
}

// What a perfect mirror that is as rough as the surface would show.
float3 mirroredLight(VisibleSurface surface, FoundLight light, float3 sun, float3 around)
{
    // Without reflection rays there are only the highlights of emissive blocks, and metals would be black.
    if (!frame.has(Feature::SpecularReflections))
        return sun + around + light.reflection;

    float diffuseShare = smoothstep(MAX_TRACED_ROUGHNESS - 0.1, MAX_TRACED_ROUGHNESS, surface.roughness);
    return lerp(light.reflection, around, diffuseShare) + sunHighlight(surface, light);
}

// Linear. `srgbAlbedo` is the surface's own color, `emission` the light that it gives off.
public float3 litSurface(VisibleSurface surface, float3 srgbAlbedo, float3 emission, Gloss gloss, FoundLight light)
{
    float3 albedo = srgbToLinear(srgbAlbedo);
    float3 sun = sunlightReaching(surface, light);
    float3 around = lightAround(surface, light, shareBesideGlow(emission, albedo));
    float3 mirrored = specularReflectance(gloss.straightOn(albedo), saturate(dot(surface.normal, surface.view)),
        surface.roughness);
    float3 color = albedo * (1 - gloss.metalness) * (1 - mirrored) * (sun + around)
        + mirrored * mirroredLight(surface, light, sun, around) + emission;
    return addTransmittedLight(color, surface.foliage, surface.view, length(surface.position), light.sunVisibility);
}
