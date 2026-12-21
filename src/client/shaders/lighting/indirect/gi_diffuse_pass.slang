// Traces one ray for the light that a surface reflects evenly, takes the light on what it hits from the radiance cache,
// and adds the light of emissive blocks from the ReSTIR DI passes.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.denoised_light;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.brdf;
import translucency.translucent_rays;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;

// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);

// What a ray for diffuse light has found.
struct DiffuseBounce
{
    // Light over pi. That of the sky still lacks the tint of the glass and water that it came through.
    float3 radiance;
    // From where the ray starts to where the light comes from. In the sky, the unit vector to there.
    float3 way;
    bool isSky;
};

// What the surface that a ray hit sends back along it. Each pixel's ray ends in another cell every frame and the
// denoiser averages them, so a cell's first sample will do. Where there is none yet, vanilla's light levels stand in
// without the sun, as at the end of the cache's own paths: a shadow ray for those few took a third of this shader.
float3 lightFrom(Reflector reflector)
{
    Surface surface = reflector.surface;
    // What moves has no cell of its own and takes the light of the ground below it.
    CachedLight cached = reflector.hit.hasFlag(FLAG_DYNAMIC)
        ? groundLightBelow(surface.position)
        : reflector.cachedLight();
    if (cached.samples > 0)
        return reflector.cachedRadiance(cached.total());

    return reflector.radiance(illumination(surface.normal, surface.skyLight, surface.blockLight));
}

DiffuseBounce traceDiffuse(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3 direction = aboveSurface(
        sampleCosine(surface.normal, noise), surface.normal, surface.geometricNormal, surface.foliage);
    float3 origin = surface.rayOrigin(direction);

    // Skip the invisible first-person player so its soles don't burn dark footprints into the ground.
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, RayFootprint.cone(DIFFUSE_SPREAD));
    if (!hit.exists())
        return { skyLightBehind(direction, surface.skyLight), direction, true };

    // Emissive blocks light the first surface directly already.
    Reflector reflector = Reflector(hit, direction, DIFFUSE_SPREAD, 0);
    float3 way = direction * hit.distance;
    float3 light = lightFrom(reflector);
    return { clampRadiance(throughHaze(light, normalize(way), length(way))), way, false };
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!isLit(albedoImage[pixel].a))
    {
        diffuseOutput[pixel] = 0;
        return;
    }

    RayQuery<RAY_FLAG_NONE> query;
    DiffuseBounce bounce = { 0, 0, true };
    if (frame.has(Feature::DiffuseGi))
        bounce = traceDiffuse(query, pixel);

    // Windows and deep water color the sky.
    float3 tint = 1;
    if (bounce.isSky && any(bounce.radiance > 0))
    {
        // Loaded again rather than kept while tracing, for the same reason.
        VisibleSurface surface = loadVisibleSurface(pixel);
        tint = skyShare(query, surface.rayOrigin(bounce.way), bounce.way);
    }

    float4 light = float4(bounce.radiance * tint, bounce.isSky ? MAX_DISTANCE : length(bounce.way));
    float4 emissive = frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0;
    float4 all = withEmissiveLight(light, emissive);
    diffuseOutput[pixel] = toDenoiser(all.rgb, all.a, viewZImage[pixel], 1);
}
