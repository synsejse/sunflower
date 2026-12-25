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
    return sunlightOn(surface.foliage, surface.normal, surface.geometricNormal, glowTowards(surface.view))
        * light.sunVisibility;
}

// All other light on a surface, over pi. `foundShare` is how much of FoundLight.diffuse it takes.
float3 lightAround(VisibleSurface surface, FoundLight light, float foundShare)
{
    float3 around = max(minLight(surface.skyLight), frame.nightVision) * sourcelessShare(surface.normal)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (!frame.has(Feature::DiffuseGi))
        around += ambientIllumination(surface.normal, surface.skyLight);
    return around + light.diffuse * foundShare;
}

public float3 evenLightOn(VisibleSurface surface, FoundLight light)
{
    return sunlightReaching(surface, light) + lightAround(surface, light, 1);
}

// What a perfect mirror that is as rough as the surface would show.
float3 mirroredLight(VisibleSurface surface, FoundLight light, float3 sun, float3 around)
{
    // Without reflection rays there are only the highlights of emissive blocks, and metals would be black.
    if (!frame.has(Feature::SpecularReflections))
        return sun + around + light.reflection;

    // Night vision is on nothing that the rays have hit. Metals show no other light.
    float3 reflection = light.reflection + nightVisionLift(surface.skyLight) * sourcelessShare(surface.normal);
    float diffuseShare = smoothstep(MAX_TRACED_ROUGHNESS - 0.1, MAX_TRACED_ROUGHNESS, surface.roughness);
    return lerp(reflection, around, diffuseShare) + sunHighlight(surface) * light.sunVisibility;
}

// Linear. `srgbAlbedo` is the surface's own color, `emission` the light that it gives off.
public float3 litSurface(VisibleSurface surface, float3 srgbAlbedo, float3 emission, Gloss gloss, FoundLight light)
{
    float3 albedo = srgbToLinear(srgbAlbedo);
    float3 sun = sunlightReaching(surface, light);
    float3 around = lightAround(surface, light, shareBesideGlow(emission, albedo));
    float3 mirrored = specularReflectance(gloss.straightOn(albedo), saturate(dot(surface.normal, surface.view)),
        surface.roughness);
    return albedo * (1 - gloss.metalness) * (1 - mirrored) * (sun + around)
        + mirrored * mirroredLight(surface, light, sun, around) + emission;
}
