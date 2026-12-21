// Traces one ray for the light that a surface reflects evenly, takes the light on what it hits from the radiance cache,
// and adds the light of emissive blocks from the ReSTIR DI passes.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.denoised_light;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.radiance_cache.visible_light;
import lighting.surface_lighting;
import material.brdf;
import translucency.translucent_rays;

[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;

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

// A short ray can see only a small part of a cell across a corner. Take direct light at the hit if the camera
// sees that same face. A nearby pixel over the edge or on the other side of a thin wall must not count.
static const float MIN_FACE_COSINE = 0.99;
static const float MAX_PLANE_GAP = 0.01;
static const float MAX_PIXEL_GAP = 2;

float3 shortBounce(Surface surface, CachedLight cached, float distance, float cellSize)
{
    float2 uv = clipUv(mul(frame.worldToClip, float4(surface.position, 1))) - frame.jitter;
    if (!all(uv >= 0) || !all(uv < 1))
        return cached.total();

    uint2 pixel = uint2(uv * frame.size);
    if (!isLit(albedoImage[pixel].a))
        return cached.total();

    VisibleSurface visible = loadVisibleSurface(pixel);
    float3 delta = visible.position - surface.position;
    float pixelWidth = -visible.viewZ * frame.pixelSpread * frame.pictureSize.y / frame.size.y;
    if (visible.isDynamic || visible.foliage != Foliage::None
        || dot(visible.geometricNormal, surface.geometricNormal) < MIN_FACE_COSINE
        || abs(dot(delta, surface.geometricNormal)) > MAX_PLANE_GAP
        || length(delta) > min(MAX_PIXEL_GAP * pixelWidth, cellSize * 0.5))
        return cached.total();

    float3 sunlight;
    float3 direct = visibleDirectLight(pixel, visible, sunlight);
    return cached.atHit(direct, distance, cellSize);
}

// The denoiser averages these rays, so a cell's first sample will do. Vanilla light stands in for missing cells.
float3 lightFrom(Reflector reflector)
{
    Surface surface = reflector.surface;
    if (reflector.isCacheable())
    {
        CacheCell cell = CacheCell(surface.position, surface.geometricNormal, surface.foliage);
        CachedLight cached = lightForHit(surface.position, surface.geometricNormal, surface.foliage);
        if (cached.samples > 0)
        {
            float3 light = cached.total();
            if (reflector.hit.distance < cell.size && surface.foliage == Foliage::None)
                light = shortBounce(surface, cached, reflector.hit.distance, cell.size);
            return reflector.cachedRadiance(light);
        }
    }
    else if (reflector.hit.hasFlag(FLAG_DYNAMIC))
    {
        CachedLight ground = groundLightBelow(surface.position);
        if (ground.samples > 0)
            return reflector.cachedRadiance(ground.total());
    }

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
    DiffuseBounce bounce = { 0, 0, false };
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
    diffuseOutput[pixel] = toDenoiser(light, emissive, viewZImage[pixel], 1);
}
