// Picks an emitter for each surface: first one of a few random ones by how much light it would give, then either that or
// what this surface had last frame. Many frames thus share the work of finding the lights that matter.
import direct_light;
import frame;
import lights;
import noise;
import reservoir;
import surface;
// --- Milestone #9 ---
import scene_effects;
// --- End of Milestone #9 ---

[[vk::binding(5, 1)]] StructuredBuffer<PackedReservoir> prevReservoirs;
[[vk::binding(6, 1)]] RWStructuredBuffer<PackedReservoir> reservoirs;

static const uint RANDOM_STREAM = 0;
static const uint CANDIDATES = 8;
// --- Milestone #9 ---
static const uint ENTITY_CANDIDATES = 4;
// --- End of Milestone #9 ---
// Frames that the past may count for. More would be smoother, but slower to notice changes.
static const float MAX_CONFIDENCE = 20;

// The best of this frame's candidates, which counts as one frame.
Selection drawCandidates(VisibleSurface surface, inout Random random)
{
    Selection selection = Selection();
    LightCell cell = LightCell(surface.position);
    for (uint i = 0; i < CANDIDATES && !cell.isEmpty(); i++)
    {
        uint key;
        float probability;
        Emitter emitter = cell.draw(random, key, probability);
        float2 point = random.next2();
        float value = importance(surface, emitter, emitter.samplePoint(point));
        selection.add(random, key, point, value, value / (probability * CANDIDATES));
    }

    // --- Milestone #9 ---
    uint entityDraws = min(sceneEffects.entityLightCount, ENTITY_CANDIDATES);
    for (uint draw = 0; draw < entityDraws; draw++)
    {
        uint key;
        float probability;
        Emitter emitter = drawEntityLight(draw, entityDraws, random, key, probability);
        float2 point = random.next2();
        float value = emitter.range > 0 ? importance(surface, emitter, emitter.samplePoint(point)) : 0;
        selection.add(random, key, point, value, value / (probability * entityDraws));
    }
    // --- End of Milestone #9 ---

    // Not part of the grid, so it has to be drawn every time.
    if (hasHeldLight())
    {
        Emitter emitter = heldEmitter();
        float2 point = random.next2();
        float value = importance(surface, emitter, emitter.samplePoint(point));
        selection.add(random, HELD_KEY, point, value, value);
    }
    return selection;
}

// What the surface had picked last frame, with a confidence of 0 if it wasn't visible then.
Reservoir loadPrevious(uint2 pixel, VisibleSurface surface)
{
    if (frame.hasReservoirHistory == 0)
        return Reservoir.none();

    float4 motion = motionVectorImage[pixel];
    float2 prevUv = pixelUv(pixel) + motion.xy;
    if (any(prevUv < 0) || any(prevUv >= 1))
        return Reservoir.none();

    uint2 prevPixel = min(uint2(prevUv * frame.size), frame.size - 1);
    Reservoir previous = Reservoir.unpack(prevReservoirs[prevPixel.x + prevPixel.y * frame.size.x]);
    if (!surface.isLike(previous.normal, previous.viewZ, surface.viewZ + motion.z))
        return Reservoir.none();

    previous.confidence = min(previous.confidence, MAX_CONFIDENCE);
    return previous;
}

Reservoir resample(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a))
        return Reservoir.none();

    VisibleSurface surface = loadVisibleSurface(pixel);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    Selection current = drawCandidates(surface, random);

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
        float value = importance(surface, emitter, emitter.samplePoint(previous.point));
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
