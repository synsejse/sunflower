// Rays that go on through water and glass: some collect all such surfaces on their way, others what is left of the
// light that they follow back to its source.
module translucent_rays;
import atmosphere;
import frame;
import terrain;
import tracing;
import water_glass;

public static const uint MAX_LAYERS = 8;

// What light a ray belongs to, as blocks tint each kind differently.
enum LightKind
{
    Sun,
    Emitter,
    Sky,
};

// The nearest translucent surfaces along a ray, from near to far.
public struct LayerStack
{
    public SceneHit hits[MAX_LAYERS];
    public uint count;

    [mutating]
    public void insert(SceneHit hit)
    {
        if (count == MAX_LAYERS && hit.distance >= hits[MAX_LAYERS - 1].distance)
            return;

        uint slot = min(count, MAX_LAYERS - 1);
        while (slot > 0 && hits[slot - 1].distance > hit.distance)
        {
            hits[slot] = hits[slot - 1];
            slot--;
        }
        hits[slot] = hit;
        count = min(count + 1, MAX_LAYERS);
    }
};

// Adds the translucent surfaces between two distances along a ray. `travelled` is how far the light has come before the
// ray's origin, and counts towards the distances in `layers`.
public void traceLayers(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float start, float end,
                        float travelled, inout LayerStack layers)
{
    if (end <= start)
        return;

    RayDesc ray = { origin, start, direction, end };
    query.TraceRayInline(scene, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, MASK_TRANSLUCENT, ray);
    // --- Milestone #9 ---
    float waterMaskDistance = MAX_DISTANCE;
    // --- End of Milestone #9 ---
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        candidate.distance += travelled;
        if (candidate.hasFlag(FLAG_WATER_MASK))
        {
            waterMaskDistance = min(waterMaskDistance, candidate.distance);
            continue;
        }
        Surface surface = candidate.surface(direction);
        float alpha = sampleSurface(candidate, surface, candidate.distance * frame.pixelSpread).a;
        if (isLayerVisible(surface, alpha, TRANSLUCENT_ALPHA))
            layers.insert(candidate);
    }

    // --- Milestone #9 ---
    if (waterMaskDistance < MAX_DISTANCE)
    {
        uint kept = 0;
        for (uint i = 0; i < layers.count; i++)
        {
            if (layers.hits[i].distance > waterMaskDistance && isWater(layers.hits[i].material()))
                continue;
            layers.hits[kept++] = layers.hits[i];
        }
        layers.count = kept;
    }
    // --- End of Milestone #9 ---
}

// The share of light that gets through all blocks between a surface and its source, 0 if any is opaque.
float3 tintAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance, uint mask,
                 LightKind light, float skyLight)
{
    if (distance <= 0)
        return 1;

    float3 tint = 1;
    RayDesc ray = { origin, 0, direction, distance };
    query.TraceRayInline(scene, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        mask, ray);
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        GeometryRecord record = geometryRecords[candidate.record];
        bool isTranslucent = record.layer == LAYER_TRANSLUCENT;
        // Particles, boat water masks and translucent parts of entities cast no shadow.
        if (isTranslucent && (candidate.hasFlag(FLAG_DYNAMIC) || candidate.hasFlag(FLAG_WATER_MASK)))
            continue;

        Surface surface = candidate.surface(direction);
        // All of a glass block tints light like its middle, not only where it is connected.
        if (surface.connections != 0 && frame.fancyGlass != 0)
            surface.uv = surface.spriteMiddle;
        float4 texel = sampleSurface(candidate, surface, 0);
        if (!isTranslucent)
        {
            if (texel.a >= cutoutAlpha(record))
                query.CommitNonOpaqueTriangleHit();
            continue;
        }
        if (surface.isCovered && frame.fancyGlass != 0)
            continue;

        switch (light)
        {
        case LightKind::Sun:
            tint *= sunTintOf(surface, texel, skyLight);
            break;
        case LightKind::Emitter:
            tint *= emitterTintOf(surface, texel);
            break;
        case LightKind::Sky:
            tint *= skyTintOf(surface, texel, candidate.distance);
            break;
        }
    }
    return query.CommittedStatus() == COMMITTED_NOTHING ? tint : 0;
}

// How much light of the sun, the moon or the End reaches a point, gamma-encoded. `skyLight` is that of the surface there.
public float3 sunTint(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float skyLight)
{
    if (frame.lightStrength <= 0)
        return 0;
    if (frame.sunShadows == 0)
        return 1;
    return tintAlong(query, origin, frame.lightDirection, MAX_DISTANCE,
        MASK_OPAQUE | MASK_SHADOW_ONLY | MASK_TRANSLUCENT, LightKind::Sun, skyLight);
}

// The same as a share of directRadiance, linear.
public float3 sunShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float skyLight)
{
    return celestialShare(sunTint(query, origin, skyLight));
}

// For light of emissive blocks, linear. `mask` is for what is opaque.
public float3 emitterShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance,
                           uint mask)
{
    return tintAlong(query, origin, direction, distance, mask | MASK_TRANSLUCENT, LightKind::Emitter, 0);
}

// For light of the sky, linear, once a ray has found nothing opaque in its way.
public float3 skyShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction)
{
    return min(tintAlong(query, origin, direction, MAX_DISTANCE, MASK_TRANSLUCENT, LightKind::Sky, 0), 1);
}
