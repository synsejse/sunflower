// What a visible surface makes of the light of an emitter, for the ReSTIR passes.
module direct_light;
import common.color;
import common.frame;
import common.math;
import common.visible_surface;
import foliage.foliage;
import lighting.emissive.light_grid;
import material.brdf;

// About the share that surfaces reflect of what a perfect mirror would.
public static const float SPECULAR_IMPORTANCE = 0.1;

public struct DirectLight
{
    public float3 diffuse;
    // As a perfect mirror's, like the light that reflection rays find.
    public float3 specular;
};

// How much of the emitters' highlights reflection rays leave to direct light: they hit emitters by themselves on smooth
// surfaces, where drawing lights would find a point of them that shows up in the highlight only by chance. The roughest
// ones show no highlights of their own.
public float directSpecularShare(float roughness)
{
    if (!frame.has(Feature::SpecularReflections))
        return 1;
    return roughness < MAX_TRACED_ROUGHNESS ? smoothstep(0.2, 0.4, roughness) : 0;
}

// How much of what a surface mirrors besides emitters it takes from the samples of ReSTIR PT. On smooth surfaces those
// of its neighbours are of no use.
public float sharedSpecularShare(float roughness)
{
    return frame.has(Feature::RestirPt) && frame.has(Feature::SpecularReflections) ? directSpecularShare(roughness) : 0;
}

// Light of an emitter's point on a surface that nothing shades.
public DirectLight directLight(VisibleSurface surface, float highlightShare, Emitter emitter, float3 point)
{
    float3 direction = directionOrZero(point - surface.position);
    float cosLight = emitterCosine(surface.foliage, surface.normal, surface.geometricNormal, direction);
    float share = surface.shareFrom(direction);
    if (cosLight <= 0 || all(direction == 0) || share <= 0)
        return { 0, 0 };

    float3 radiance = emitter.radianceAt(surface.position, point) * share;
    float highlight = 0;
    if (highlightShare > 0)
        highlight = highlightShare * specularResponse(surface.normal, surface.view, direction, surface.roughness);
    return { radiance * cosLight, radiance * highlight };
}

// What reservoirs draw lights in proportion to. Must be above 0 wherever directLight is.
public float importance(VisibleSurface surface, float highlightShare, Emitter emitter, float3 point)
{
    DirectLight light = directLight(surface, highlightShare, emitter, point);
    return luminance(light.diffuse) + luminance(light.specular) * SPECULAR_IMPORTANCE;
}
