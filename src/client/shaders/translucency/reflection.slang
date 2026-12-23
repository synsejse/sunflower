// The part of a reflection in front of the opaque surface or sky, shared by glossy blocks, glass and water.
module reflection;
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import sky.clouds;
import sky.sky;
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.water_glass;

// A reflected layer sends no further reflection or shadow rays, so it is in the sun wherever the sky reaches.
public SceneHit traceReflection(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                                RayFootprint footprint, inout Random random, out AirLayer result)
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
                CachedLight cached = cachedLightThrough(surface, random);
                float3 light = cached.isKnown
                    ? cached.light
                    : illumination(material.normal, surface.skyLight, surface.blockLight);
                if (!cached.isKnown || !takesSunInDepth(surface))
                    light += directRadiance() * directCosine(material.normal) * surface.skyLight;
                color *= linearToGamma(light + nightVisionLift(surface.skyLight));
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
