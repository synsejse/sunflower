// What a visible surface makes of the light of an emitter, for the ReSTIR passes.
module direct_light;
import common.color;
import common.frame;
import common.math;
import common.gbuffer_surface;
import foliage.foliage;
import lighting.emissive.light_grid;
import material.brdf;
import material.material_response;

public struct DirectLight
{
    public float3 diffuse;
    // Before specularReflectance, like the light that reflection rays find.
    public float3 specular;
};

// How much of the emitters' highlights reflection rays leave to direct light: they hit emitters by themselves on smooth
// surfaces, where drawing lights would find a point of them that shows up in the highlight only by chance.
public float directSpecularShare(float roughness)
{
    return frame.has(Feature::SpecularReflections) ? smoothstep(0.2, 0.4, roughness) : 1;
}

// All candidates for one surface share the same conversion from reflected light to the denoiser's input.
public float highlightScale(VisibleSurface surface)
{
    float share = directSpecularShare(surface.roughness);
    if (share <= 0 || isPlant(surface.foliage) || isMatte(surface.roughness))
        return 0;

    float cosView = saturate(dot(surface.normal, surface.view));
    return share / specularReflectance(cosView, surface.roughness);
}

// Light of an emitter's point on a surface that nothing shades.
public DirectLight directLight(VisibleSurface surface, float scale, Emitter emitter, float3 point)
{
    float3 direction = directionOrZero(point - surface.position);
    float cosLight = emitterCosine(surface.foliage, surface.normal, direction);
    if (cosLight <= 0 || all(direction == 0) || surface.isTurnedFrom(direction))
        return { 0, 0 };

    float3 radiance = emitter.radianceAt(surface.position, point);
    float highlight = 0;
    if (scale > 0)
        highlight = scale * specularResponse(surface.normal, surface.view, direction, surface.roughness);
    return { radiance * cosLight, radiance * highlight };
}

// What reservoirs draw lights in proportion to. Must be above 0 wherever directLight is.
public float importance(VisibleSurface surface, float scale, Emitter emitter, float3 point)
{
    DirectLight light = directLight(surface, scale, emitter, point);
    return luminance(light.diffuse) + luminance(light.specular) * 0.1;
}
