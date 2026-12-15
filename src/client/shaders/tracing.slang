// The scene as rays see it, for the passes that trace.
module tracing;
import anisotropic;
import terrain;
import water_glass;

// SceneBindings binds these.
[[vk::binding(1, 0)]] public RaytracingAccelerationStructure scene;
[[vk::binding(2, 0)]] public StructuredBuffer<GeometryRecord> geometryRecords;
// TextureTable fills the slots that geometryRecords refer to.
[[vk::binding(3, 0)]] public Sampler2D<float4> textures[];

// The slot that all terrain samples, TextureTable.BLOCK_ATLAS.
static const uint BLOCK_ATLAS = 0;

public static const float MAX_DISTANCE = 4096;
// Vanilla's alpha thresholds.
static const float CUTOUT_ALPHA = 0.5;
static const float DYNAMIC_CUTOUT_ALPHA = 0.1;
public static const float TRANSLUCENT_ALPHA = 0.1;

public struct SceneHit
{
    // MAX_DISTANCE when nothing was hit.
    public float distance;
    public uint record;
    public uint triangle;
    public float2 barycentrics;

    public Surface surface(float3 rayDirection)
    {
        return loadSurface(geometryRecords[record], triangle, barycentrics, rayDirection);
    }

    // --- Milestone #3 ---
    public uint material()
    {
        return loadTranslucentMaterial(geometryRecords[record], triangle);
    }

    public bool hasFlag(uint flag)
    {
        return (geometryRecords[record].flags & flag) != 0;
    }
};

// Texture times vertex colour. `footprint` is the width of what one sample has to cover, 0 for the sharpest mip level.
public float4 sampleSurface(SceneHit hit, Surface surface, float footprint)
{
    uint slot = NonUniformResourceIndex(geometryRecords[hit.record].textureIndex);
    uint width, height, levels;
    textures[slot].GetDimensions(0, width, height, levels);
    float texels = footprint * surface.uvDensity * sqrt(float(width) * float(height));
    return textures[slot].SampleLevel(connectedUv(surface), log2(max(texels, 1))) * surface.tint;
}

// --- Milestone #10 ---
// The same for a ray that knows its exact footprint. Like Complementary Shaders, only opaque terrain makes use of it.
public float4 sampleSurface(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    GeometryRecord record = geometryRecords[hit.record];
    if (footprint.maxAnisotropy <= 1 || (record.flags & FLAG_DYNAMIC) != 0 || record.layer == LAYER_TRANSLUCENT)
        return sampleSurface(hit, surface, hit.distance * footprint.spread);

    return surface.tint * sampleAnisotropic(textures[BLOCK_ATLAS], record, hit.triangle, surface.uv, direction,
        hit.distance, footprint);
}
// --- Milestone #10 ---

public SceneHit candidateHit(RayQuery<RAY_FLAG_NONE> query)
{
    SceneHit candidate;
    candidate.distance = query.CandidateTriangleRayT();
    candidate.record = query.CandidateInstanceID() + query.CandidateGeometryIndex();
    candidate.triangle = query.CandidatePrimitiveIndex();
    candidate.barycentrics = query.CandidateTriangleBarycentrics();
    return candidate;
}

public float cutoutAlpha(GeometryRecord record)
{
    return (record.flags & FLAG_DYNAMIC) != 0 ? DYNAMIC_CUTOUT_ALPHA : CUTOUT_ALPHA;
}

// A shader passes the same RayQuery variable for all of its rays, because on RADV each further one slows the whole
// shader. `water` receives the nearest water surface on the way, if the mask includes translucent ones; those never stop
// the ray.
public void trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint flags, uint mask,
                  RayFootprint footprint, out SceneHit hit, out SceneHit water)
{
    hit = {};
    hit.distance = MAX_DISTANCE;
    water = hit;

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    query.TraceRayInline(scene, flags | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, ray);
    // --- Milestone #9 ---
    float waterMaskDistance = MAX_DISTANCE;
    // --- End of Milestone #9 ---
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        GeometryRecord record = geometryRecords[candidate.record];
        // --- Milestone #9 ---
        if ((record.flags & FLAG_WATER_MASK) != 0)
        {
            waterMaskDistance = min(waterMaskDistance, candidate.distance);
            continue;
        }
        // --- End of Milestone #9 ---
        if (record.layer == LAYER_TRANSLUCENT)
        {
            if (candidate.distance < water.distance && isWater(candidate.material()))
                water = candidate;
            continue;
        }

        float alpha = sampleSurface(candidate, candidate.surface(direction), direction, footprint).a;
        if (alpha >= cutoutAlpha(record))
            query.CommitNonOpaqueTriangleHit();
    }

    // --- Milestone #9 ---
    if (water.distance > waterMaskDistance)
    {
        water = {};
        water.distance = MAX_DISTANCE;
    }
    // --- End of Milestone #9 ---

    if (query.CommittedStatus() == COMMITTED_TRIANGLE_HIT)
    {
        hit.distance = query.CommittedRayT();
        hit.record = query.CommittedInstanceID() + query.CommittedGeometryIndex();
        hit.triangle = query.CommittedPrimitiveIndex();
        hit.barycentrics = query.CommittedTriangleBarycentrics();
    }
}

// --- Milestone #10 ---
// For rays that don't belong to a pixel. `spread` is how much wider they get with distance.
public void trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint flags, uint mask,
                  float spread, out SceneHit hit, out SceneHit translucent)
{
    trace(query, origin, direction, flags, mask, RayFootprint.cone(spread), hit, translucent);
}
// --- Milestone #10 ---

// Whether anything opaque is closer than `distance`. Ends at whatever the ray meets first, which makes it cheaper than
// trace.
public bool isOccluded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance, uint mask)
{
    if (distance <= 0)
        return false;

    RayDesc ray = { origin, 0, direction, distance };
    query.TraceRayInline(scene, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        mask, ray);
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        float alpha = sampleSurface(candidate, candidate.surface(direction), 0).a;
        if (alpha >= cutoutAlpha(geometryRecords[candidate.record]))
            query.CommitNonOpaqueTriangleHit();
    }
    return query.CommittedStatus() != COMMITTED_NOTHING;
}

// The same for light that also shines through glass and water, up to MAX_DISTANCE. `translucent` receives the nearest
// such surface that it meets.
public bool isOccluded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, out SceneHit translucent)
{
    translucent = {};
    translucent.distance = MAX_DISTANCE;

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    query.TraceRayInline(scene, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        MASK_OPAQUE | MASK_TRANSLUCENT | MASK_SHADOW_ONLY, ray);
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        GeometryRecord record = geometryRecords[candidate.record];
        // --- Milestone #9 ---
        if ((record.flags & FLAG_WATER_MASK) != 0)
            continue;
        // --- End of Milestone #9 ---
        float alpha = sampleSurface(candidate, candidate.surface(direction), 0).a;
        if (record.layer == LAYER_TRANSLUCENT)
        {
            if (alpha >= TRANSLUCENT_ALPHA && candidate.distance < translucent.distance)
                translucent = candidate;
        }
        else if (alpha >= cutoutAlpha(record))
        {
            query.CommitNonOpaqueTriangleHit();
        }
    }
    return query.CommittedStatus() != COMMITTED_NOTHING;
}
