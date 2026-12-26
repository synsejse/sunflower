// Traces one ray for the highlight of each glossy surface, lights what it hits, and adds the highlights of emissive
// blocks from the ReSTIR passes. With Feature.RestirPt it leaves rough surfaces to restir_pt_spatial_pass.hlsl.
import air.air_layer;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import lighting.direct_light;
import lighting.indirect.light_path;
import lighting.surface_lighting;
import material.brdf;
import translucency.reflection;
import translucency.translucent_light;

// Spatial DI wrote this pixel's emissive highlight before the compute barrier.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

static const uint RANDOM_STREAM = 4;
// Sets the ray apart from that of gi_diffuse_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(41, 11);

// The light, and how far away it comes from.
float4 traceSpecular(uint2 pixel, VisibleSurface surface)
{
    float sharedShare = sharedSpecularShare(surface.roughness);
    if (sharedShare == 1)
        return 0;

    // Emitters are only missing in the shared part, so this one shows all of them.
    float emitterShare = sharedShare > 0 ? 1 : 1 - directSpecularShare(surface.roughness);
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3 direction = mirror(surface, noise);
    float spread = frame.textureSpread + surface.roughness * surface.roughness * 0.5;
    RayFootprint footprint = RayFootprint.cone(direction, spread);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;
    AirLayer layers;
    SceneHit hit = traceReflection(query, surface.rayOrigin(direction), direction, footprint,
        mirrorShare(surface.roughness), VanillaLayerLight(), layers);
    float3 color = 0;
    if (hit.exists())
    {
        PathVertex vertex = PathVertex(hit, direction, footprint, emitterShare);
        color = linearToGamma(vertex.radiance(query, direction, random));
    }
    else if (seesSky(surface.skyLight))
    {
        // Rough surfaces rarely find the sun, so the composite pass adds its highlight there.
        color = skyInMirror(surface.position, direction, mirrorShare(surface.roughness), spread, noise.x);
    }
    return float4(clampRadiance(gammaToLinear(layers.over(color))) * (1 - sharedShare), hit.distance);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!isLit(albedoImage[pixel].a) || normalRoughnessImage[pixel].w >= MAX_TRACED_ROUGHNESS)
    {
        specularOutput[pixel] = 0;
        return;
    }

    float4 reflected = 0;
    if (frame.has(Feature::SpecularReflections))
        reflected = traceSpecular(pixel, loadVisibleSurface(pixel));

    float4 emissive = frame.has(Feature::EmissiveLights) ? specularOutput[pixel] : 0;
    emissive.rgb = clampRadiance(emissive.rgb);
    specularOutput[pixel] = withEmissiveLight(reflected, emissive);
}
