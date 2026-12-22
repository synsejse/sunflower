// The part of a reflection in front of the opaque surface or sky, shared by glossy blocks, glass and water.
module reflection;
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.surface_lighting;
import sky.clouds;
import sky.sky;
import translucency.translucent_rays;
import translucency.water_glass;

// A reflected layer uses the block and sky light at the hit. It sends no further reflection or shadow rays.
public SceneHit traceReflection(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                                RayFootprint footprint, out AirLayer result)
{
    bool clearBehind;
    SceneHit end = traceBeyondTurn(query, origin, direction, footprint, clearBehind, MASK_SHADOW_ONLY);
    result = AirLayer();
    if (!clearBehind)
    {
        LayerStack layers;
        layers.count = 0;
        traceLayers(query, origin, direction, footprint, TURN_BIAS, end.distance, 0, layers);
        float groundHeight = end.exists() ? origin.y + direction.y * end.distance : -MAX_DISTANCE;
        for (uint i = 0; i < layers.count; i++)
        {
            SceneHit hit = layers.hits[i];
            Surface surface = hit.surface(direction);
            float4 texel = layerTexel(hit, surface, direction, footprint);
            float depth = end.distance - hit.distance;
            if (i + 1 < layers.count && !isWater(layers.hits[i + 1].translucentBlock()))
                depth = layers.hits[i + 1].distance - hit.distance;
            LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance, depth, groundHeight);
            float3 color = material.color;
            if (!hit.hasFlag(FLAG_UNLIT))
            {
                color *= linearToGamma(illumination(material.normal, surface.skyLight, surface.blockLight)
                    + directRadiance() * directCosine(material.normal) * surface.skyLight
                    + nightVisionLift(surface.skyLight));
            }

            AirLayer fog = reflectedFog(origin, direction, hit.distance, false);
            if (hit.hasFlag(FLAG_ADDITIVE))
                result.light += result.transmittance * material.opacity * color * fog.transmittance;
            else
                result.append(fog.over(color), material.opacity);
        }
    }

    AirLayer fog = reflectedFog(origin, direction, end.distance, !end.exists());
    result.light = result.over(fog.light);
    result.transmittance *= fog.transmittance;
    return end;
}

// What a reflected ray sees where it has hit nothing, gamma-encoded. `discShare` as for reflectedSky, `noise` hides the
// steps through clouds and aurora.
public float3 skyInMirror(float3 position, float3 direction, float discShare, float noise)
{
    float3 sky = linearToGamma(reflectedSky(direction, discShare, noise));
    return frame.has(Feature::Clouds) ? reflectedClouds(position, direction, noise).air.over(sky) : sky;
}
