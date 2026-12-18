// Traces one ray for the light that a surface reflects evenly and lights what it hits. With ReSTIR GI, picks between
// that and what the surface had last frame, and leaves the rest to restir_gi_spatial_pass.slang. Otherwise this is all,
// and the light of emissive blocks from the ReSTIR DI passes gets added.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.indirect.gi_bounce;
import lighting.indirect.gi_reservoir;
import lighting.radiance_cache.radiance_cache;
import lighting.reservoir_history;
import lighting.surface_lighting;
import material.brdf;
import translucency.translucent_rays;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
// Last frame's, see lightConfidence. What lamps cast on a surface they also cast on what it gets its light from.
[[vk::binding(6, 1)]] Texture2D<float> prevLightConfidence;
// Only without Feature.RestirGi, the buffers only with it.
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
[[vk::binding(8, 1)]] StructuredBuffer<PackedGiReservoir> prevReservoirs;
[[vk::binding(9, 1)]] RWStructuredBuffer<PackedGiReservoir> reservoirs;

static const uint RANDOM_STREAM = 2;
static const uint RESAMPLING_STREAM = 6;
// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);
// Frames that the past may count for. More would be smoother, but slower to notice changes.
static const float MAX_CONFIDENCE = 20;
// A sample that keeps being picked would show light that is long gone. After so many frames it has to make way.
static const uint MAX_AGE = 30;
// How much Frame.cloudLightChange may add up to over these frames. Nothing is left after someone has set the clock.
static const float MAX_LIGHT_CHANGE = 0.1;

// What the surface that a ray hit sends back along it.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, Reflector reflector, uint2 pixel)
{
    CachedLight cached = reflector.cachedLight();
    if (cached.isWarm())
        return reflector.cachedRadiance(cached.total());

    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    return reflector.radiance(reflector.directLight(query, random) + reflector.vanillaIndirectLight());
}

// The sample's point is relative to where the ray starts. Light of the sky still lacks its tint.
GiSample traceDiffuse(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3 direction = aboveSurface(
        sampleCosine(surface.normal, noise), surface.normal, surface.geometricNormal, surface.foliage);
    float3 origin = surface.rayOrigin(direction);

    // Skip the invisible first-person player so its soles don't burn dark footprints into the ground.
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, RayFootprint.cone(DIFFUSE_SPREAD));
    if (!hit.exists())
        return GiSample.inSky(direction, skyLightBehind(direction, surface.skyLight));

    // Emissive blocks light the first surface directly already.
    Reflector reflector = Reflector(hit, direction, DIFFUSE_SPREAD, 0);
    // One number less than direction and distance to keep while lightFrom traces, and the normal only as one number:
    // anything more would take another step of registers, which leaves room for 12 instead of 16 waves at a time.
    GiSample sample = GiSample.onSurface(direction * hit.distance, 0, reflector.surface.geometricNormal);
    float3 light = lightFrom(query, reflector, pixel);
    sample.radiance = clampRadiance(throughHaze(light, normalize(sample.point), length(sample.point)));
    return sample;
}

// What the surface had picked last frame, as seen from this one's camera. Has a confidence of 0 if the surface wasn't
// visible then, or if what it had found can't be used from where it is now.
GiReservoir loadPrevious(uint2 pixel, VisibleSurface surface)
{
    float maxConfidence = min(confidenceLimit(surface, MAX_CONFIDENCE),
        floor(MAX_LIGHT_CHANGE / max(frame.cloudLightChange, 1e-6)));
    if (!frame.has(Feature::GiReservoirHistory) || maxConfidence < 1)
        return GiReservoir.none();

    float4 motion = motionVectorImage[pixel];
    float2 prevUv = pixelUv(pixel) + motion.xy;
    if (any(prevUv < 0) || any(prevUv >= 1))
        return GiReservoir.none();

    uint2 prevPixel = min(uint2(prevUv * frame.size), frame.size - 1);
    GiReservoir previous = GiReservoir.none();
    int2 other = swapped(prevPixel);
    if (all(other >= 0) && all(other < int2(frame.size)))
        previous = GiReservoir.unpack(prevReservoirs[other.x + other.y * frame.size.x]);
    // At the edge of a surface the other pixel is on the next one.
    if (!surface.isLike(previous.normal, previous.viewZ, surface.viewZ + motion.z))
        previous = GiReservoir.unpack(prevReservoirs[prevPixel.x + prevPixel.y * frame.size.x]);
    if (!surface.isLike(previous.normal, previous.viewZ, surface.viewZ + motion.z) || previous.age >= MAX_AGE)
        return GiReservoir.none();

    previous.age++;
    if (!previous.sample.isSky)
    {
        previous.sample.point -= frame.cameraDelta;
        if (!isFairJacobian(previous.sample.solidAngleFrom(surface.position) / previous.solidAngle))
            return GiReservoir.none();
    }
    previous.confidence = min(previous.confidence, maxConfidence) * lightConfidence(prevLightConfidence, prevPixel);
    return previous;
}

// Picks either what this frame's ray has found or what stands for those of the past, by how much light each gives.
// `isCurrent` is whether it was the former.
GiReservoir resample(uint2 pixel, VisibleSurface surface, GiSample current, out bool isCurrent)
{
    GiReservoir result = loadPrevious(pixel, surface);
    float confidence = 1 + result.confidence;

    // The density of the ray cancels out with its part in the light.
    float currentDensity = current.densityOn(surface);
    float currentLight = currentDensity > 0 ? luminance(current.radiance) : 0;
    float previousDensity = result.sample.densityOn(surface);
    float previousLight =
        luminance(result.sample.radiance) * previousDensity * result.weight * result.confidence;

    float total = currentLight + previousLight;
    Random random = Random(pixel, frame.frameIndex, RESAMPLING_STREAM);
    float density = previousDensity;
    isCurrent = random.next() * total >= previousLight;
    if (isCurrent)
    {
        result.sample = current;
        result.age = 0;
        density = currentDensity;
    }

    float importance = luminance(result.sample.radiance) * density;
    result.weight = importance > 0 ? total / (confidence * importance) : 0;
    result.confidence = confidence;
    result.normal = surface.normal;
    result.viewZ = surface.viewZ;
    result.solidAngle = result.sample.solidAngleFrom(surface.position);
    return result;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    uint index = pixel.x + pixel.y * frame.size.x;
    bool isResampled = frame.has(Feature::RestirGi);
    if (!isLit(albedoImage[pixel].a))
    {
        if (isResampled)
            reservoirs[index] = GiReservoir.none().pack();
        else
            diffuseOutput[pixel] = 0;
        return;
    }

    RayQuery<RAY_FLAG_NONE> query;
    GiSample sample = GiSample.inSky(0, 0);
    if (frame.has(Feature::DiffuseGi))
        sample = traceDiffuse(query, pixel);

    // Loaded again rather than kept while tracing, for the same reason.
    VisibleSurface surface = loadVisibleSurface(pixel);
    float3 point = sample.point;
    bool isPicked = true;
    GiReservoir reservoir = GiReservoir.none();
    if (isResampled)
    {
        if (!sample.isSky)
            sample.point += surface.rayOrigin(sample.point);
        reservoir = resample(pixel, surface, sample, isPicked);
    }

    // Windows and deep water color the sky. The reservoir remembers how, so this ray is only for what is new in it.
    float3 tint = 1;
    if (isPicked && sample.isSky && any(sample.radiance > 0))
        tint = skyShare(query, surface.rayOrigin(point), point);

    if (isResampled)
    {
        if (isPicked && sample.isSky)
            reservoir.sample.ownTint = tint;
        reservoirs[index] = reservoir.pack();
        return;
    }

    float4 light = float4(sample.radiance * tint, sample.isSky ? MAX_DISTANCE : length(point));
    float4 emissive = frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0;
    diffuseOutput[pixel] = withEmissiveLight(light, emissive);
}
