// Picks an emitter for each surface: first one of a few random ones by how much light it would give, then either that
// or what this surface had last frame. Many frames thus share the work of finding the lights that matter.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import lighting.direct_light;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.reservoir_history;

// Last frame's, see lightConfidence.
[[vk::binding(5, 1)]] Texture2D<float> prevLightConfidence;
[[vk::binding(6, 1)]] StructuredBuffer<PackedReservoir> prevReservoirs;
[[vk::binding(7, 1)]] RWStructuredBuffer<PackedReservoir> reservoirs;

static const uint RANDOM_STREAM = 0;
static const uint CANDIDATES = 8;
static const uint ENTITY_CANDIDATES = 4;
// Frames that the past may count for. More would be smoother, but slower to notice changes.
static const float MAX_CONFIDENCE = 20;
// With Feature.RadianceStyleReuse.
static const float RADIANCE_STYLE_CONFIDENCE = 1;

struct PixelTarget : ILightTarget
{
    VisibleSurface surface;
    float highlightShare;

    property float3 position
    {
        get { return surface.position; }
    }

    property bool takesHeldLight
    {
        get { return true; }
    }

    float importanceOf(Emitter emitter, float3 point)
    {
        return importance(surface, highlightShare, emitter, point);
    }
};

// What the surface had picked last frame, with a confidence of 0 if it wasn't visible then.
Reservoir loadPrevious(uint2 pixel, VisibleSurface surface)
{
    if (!frame.has(Kept::Reservoirs))
        return Reservoir.none();

    float4 motion = motionVectorImage[pixel];
    float2 prevUv = pixelUv(pixel) + motion.xy;
    if (!isOnScreen(prevUv))
        return Reservoir.none();

    uint2 prevPixel = pixelAt(prevUv);
    Reservoir previous = Reservoir.unpack(prevReservoirs[prevPixel.x + prevPixel.y * frame.size.x]);
    if (!surface.isLike(previous.normal, previous.viewZ, surface.viewZ + motion.z))
        return Reservoir.none();

    float maxConfidence = frame.has(Feature::RadianceStyleReuse) ? RADIANCE_STYLE_CONFIDENCE : MAX_CONFIDENCE;
    previous.confidence = min(previous.confidence, maxConfidence) * lightConfidence(prevLightConfidence, prevPixel);
    return previous;
}

Reservoir resample(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a))
        return Reservoir.none();

    VisibleSurface surface = loadVisibleSurface(pixel);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    // The best of this frame's candidates, which counts as one frame.
    PixelTarget target = { surface, directSpecularShare(surface.roughness) };
    Selection current = drawEmitters(target, CANDIDATES, ENTITY_CANDIDATES, random);

    // Lights that turn out to be hidden must not spread to other pixels and frames.
    float currentWeight = current.weight();
    Emitter emitter;
    if (currentWeight > 0 && emitterOf(current.key, emitter))
    {
        RayQuery<RAY_FLAG_NONE> query;
        float3 point = emitter.samplePoint(current.point);
        if (isShaded(query, surface.rayOrigin(point - surface.position), current.key, emitter, point))
            currentWeight = 0;
    }

    Reservoir previous = loadPrevious(pixel, surface);
    float confidence = 1 + previous.confidence;
    Selection selection = Selection();
    selection.add(random, current.key, current.point, current.importance,
        current.importance * currentWeight / confidence);
    if (previous.weight > 0 && emitterOf(previous.key, emitter))
    {
        float value = target.importanceOf(emitter, emitter.samplePoint(previous.point));
        selection.add(random, previous.key, previous.point, value,
            value * previous.weight * previous.confidence / confidence);
    }

    Reservoir result;
    result.key = selection.key;
    result.point = selection.point;
    result.weight = selection.weight();
    result.confidence = confidence;
    result.normal = surface.normal;
    result.viewZ = surface.viewZ;
    return result;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    reservoirs[pixel.x + pixel.y * frame.size.x] = resample(pixel).pack();
}
