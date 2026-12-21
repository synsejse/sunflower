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
import material.material_response;
import sky.atmosphere;

// The sun's reflection on a smooth surface would be brighter than the sun as the sky shows it.
static const float MAX_SUN_HIGHLIGHT = 12;
static const float SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ = 0.004;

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

// Lays highlight and reflection over a surface with Integrated PBR+. `lit` is everything else it shows, linear.
float3 glossyColor(VisibleSurface surface, MaterialResponse material, FoundLight light, float3 lit)
{
    // A material can still have a sun highlight without reflecting its surroundings.
    if (isMatte(surface.roughness) && (material.highlightStrength == 0 || all(light.sunVisibility == 0)
        || !frame.has(Feature::SpecularReflections)))
        return lit;

    float3 color = linearToGamma(lit);
    if (frame.has(Feature::SpecularReflections))
        color += material.highlight(surface.normal, surface.geometricNormal, surface.view) * light.sunVisibility;
    if (isMatte(surface.roughness) || !frame.has(Feature::SpecularReflections | Feature::EmissiveLights))
        return gammaToLinear(color);

    float reflectance = material.reflectance(saturate(dot(surface.normal, surface.view)));
    float3 reflection = linearToGamma(light.reflection) * material.reflectionTint();
    // Without reflection rays there are only the highlights of emissive blocks, which don't replace anything.
    float remaining = frame.has(Feature::SpecularReflections) ? 1 - reflectance : 1;
    return gammaToLinear(color * remaining + reflection * reflectance);
}

// The same without it: every surface is as glossy as its roughness makes it.
float3 plainColor(VisibleSurface surface, FoundLight light, float3 lit)
{
    float3 color = lit;
    if (frame.has(Feature::SpecularReflections | Feature::EmissiveLights))
    {
        float reflectance = specularReflectance(saturate(dot(surface.normal, surface.view)), surface.roughness);
        color = lit * (1 - reflectance) + light.reflection * reflectance;
    }
    if (!frame.has(Feature::SpecularReflections))
        return color;

    // The End's light has no disc that reflection rays could show.
    float share = frame.dimension == Dimension::Overworld ? 1 - mirrorShare(surface.roughness) : 1;
    // As wide as the sun's disc at least.
    float roughness = sqrt(surface.roughness * surface.roughness + SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ);
    float response = specularResponse(surface.normal, surface.view, frame.lightDirection, roughness);
    return color
        + directRadiance() * light.sunVisibility * share * highlightStrength() * min(response, MAX_SUN_HIGHLIGHT);
}

// All light that a surface reflects evenly, over pi. `foundShare` is how much of FoundLight.diffuse it takes.
public float3 evenLightOn(VisibleSurface surface, FoundLight light, float foundShare)
{
    float3 even = sunlightOn(surface.foliage, surface.normal, length(surface.position)) * light.sunVisibility
        + max(minLight(surface.skyLight), frame.nightVision)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (!frame.has(Feature::DiffuseGi))
        even += ambientIllumination(surface.normal, surface.skyLight);
    return even + light.diffuse * foundShare;
}

// Linear. `srgbAlbedo` is the surface's own color, `emission` the light that it gives off, and `material` only counts
// with Feature.IntegratedPbr.
public float3 litSurface(VisibleSurface surface, float3 srgbAlbedo, float3 emission, MaterialResponse material,
                         FoundLight light)
{
    float distance = length(surface.position);
    float3 albedo = srgbToLinear(srgbAlbedo);
    float3 lit = albedo * evenLightOn(surface, light, shareBesideGlow(emission, albedo));
    float3 color;
    if (isPlant(surface.foliage))
        color = lit + emission;
    else if (frame.has(Feature::IntegratedPbr))
        color = glossyColor(surface, material, light, lit + emission);
    else
        color = plainColor(surface, light, lit) + emission;
    return addTransmittedLight(color, surface.foliage, surface.view, distance, light.sunVisibility);
}
