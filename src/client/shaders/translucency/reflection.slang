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
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.water_glass;

// `layerLight` is that on the layers. None of them sends a ray to the sun, so they are in it wherever the sky reaches.
// `discShare` as for reflectedSky.
public SceneHit traceReflection<L : ILayerLight>(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                                                 RayFootprint footprint, float discShare, L layerLight,
                                                 out AirLayer result)
{
    bool clearBehind;
    SceneHit end = traceBeyondTurn(query, origin, direction, footprint, clearBehind,
        MASK_OUT_OF_VIEW | MASK_FIRST_PERSON);
    // The End's edge vanishes in what mods and the beams make of its sky, or islands would stand out from it.
    Optional<float3> sky = none;
    if (frame.dimension == Dimension::End)
        sky = linearToGamma(reflectedSky(direction, discShare, frame.pixelSpread, 0));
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
            LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance,
                waterBehind(layers, i, end.distance), groundHeight);
            float3 color = material.color;
            if (!hit.hasFlag(FLAG_UNLIT))
            {
                float4 light = layerLight.on(surface, material.normal);
                light.rgb += directRadiance() * surface.skyLight * (1 - light.a)
                    * shareFrom(surface, material.normal, frame.lightDirection);
                color *= linearToGamma(lightWithOwn(surface, material.normal, light.rgb));
            }

            AirLayer fog = reflectedFog(origin, direction, hit.distance, false, sky);
            if (hit.hasFlag(FLAG_ADDITIVE))
                result.light += result.transmittance * material.opacity * color * fog.transmittance;
            else
                result.append(fog.over(color), material.opacity);
        }
    }

    AirLayer fog = reflectedFog(origin, direction, end.distance, !end.exists(), sky);
    result.light = result.over(fog.light);
    result.transmittance *= fog.transmittance;
    return end;
}

// What a reflected ray sees where it has hit nothing, gamma-encoded. `discShare` and `spread` as for reflectedSky,
// `noise` hides the steps through clouds and aurora.
public float3 skyInMirror(float3 position, float3 direction, float discShare, float spread, float noise)
{
    float3 sky = linearToGamma(reflectedSky(direction, discShare, spread, noise));
    return frame.has(Feature::Clouds) ? reflectedClouds(position, direction, noise).air.over(sky) : sky;
}
