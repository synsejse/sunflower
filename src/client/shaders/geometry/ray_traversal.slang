// The scene as rays see it, for the passes that trace.
//
// A shader passes the same RayQuery variable for all of its rays, because on RADV each further one slows the whole
// shader.
module ray_traversal;
import geometry.anisotropic;
import geometry.terrain;
import geometry.vertex_light_word;
import translucency.water_glass;

// SceneBindings binds these.
[[vk::binding(1, 0)]] RaytracingAccelerationStructure scene;
[[vk::binding(2, 0)]] public StructuredBuffer<GeometryRecord> geometryRecords;
// TextureTable fills the slots that geometryRecords refer to.
[[vk::binding(3, 0)]] public Sampler2D<float4> textures[];

// The slot that all terrain samples, TextureTable.BLOCK_ATLAS.
public static const uint BLOCK_ATLAS = 0;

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

    public static SceneHit none()
    {
        return { MAX_DISTANCE, 0, 0, 0 };
    }

    public bool exists()
    {
        return distance < MAX_DISTANCE;
    }

    public Surface surface(float3 rayDirection)
    {
        return loadSurface(geometryRecords[record], triangle, barycentrics, rayDirection);
    }

    public TranslucentBlock translucentBlock()
    {
        return loadTranslucentBlock(geometryRecords[record], triangle);
    }

    public bool hasFlag(uint flag)
    {
        return geometryRecords[record].hasFlag(flag);
    }

    public bool isTranslucent()
    {
        return geometryRecords[record].layer == LAYER_TRANSLUCENT;
    }

    // Whether an opaque surface has no hole here, by the alpha of its texture.
    public bool isSolid(float alpha)
    {
        return alpha >= (hasFlag(FLAG_DYNAMIC) ? DYNAMIC_CUTOUT_ALPHA : CUTOUT_ALPHA);
    }

    // For rays without a width.
    public bool isSolid()
    {
        GeometryRecord geometry = geometryRecords[record];
        return isSolid(candidateAlpha(geometry, CutoutPoint(geometry, triangle, barycentrics), 0));
    }

    // For rays that cover as much as `footprint` says, so that the holes blur with the distance.
    public bool isSolid(float3 direction, RayFootprint footprint)
    {
        GeometryRecord geometry = geometryRecords[record];
        CutoutPoint point = CutoutPoint(geometry, triangle, barycentrics);
        // Has to see the same as sampleSurface. With a single tap, grass would be thinner from afar.
        if (footprint.isAnisotropicOn(geometry))
            return isSolid(point.alpha * sampleAnisotropic(
                textures[BLOCK_ATLAS], geometry, triangle, point.uv, direction, distance, footprint).a);

        return isSolid(candidateAlpha(geometry, point, distance * footprint.spread * point.uvDensity()));
    }
};

// The mip level at which a texel is as wide as this much of the texture.
float mipLevelFor(uint slot, float uvWidth)
{
    uint width, height, levels;
    textures[slot].GetDimensions(0, width, height, levels);
    return log2(max(uvWidth * sqrt(float(width) * float(height)), 1));
}

// The alpha of sampleSurface for opaque surfaces. `uvWidth` is how much of the texture one sample has to cover.
float candidateAlpha(GeometryRecord geometry, CutoutPoint point, float uvWidth)
{
    uint slot = NonUniformResourceIndex(geometry.textureIndex);
    float mipLevel = uvWidth > 0 ? mipLevelFor(slot, uvWidth) : 0;
    return textures[slot].SampleLevel(point.uv, mipLevel).a * point.alpha;
}

// Texture times vertex colour. `footprint` is the width of what one sample has to cover, 0 for the sharpest mip level.
public float4 sampleSurface(SceneHit hit, Surface surface, float footprint)
{
    uint slot = NonUniformResourceIndex(geometryRecords[hit.record].textureIndex);
    float mipLevel = mipLevelFor(slot, footprint * surface.uvDensity);
    return textures[slot].SampleLevel(connectedUv(surface), mipLevel) * surface.tint;
}

// The same for a ray that knows its exact footprint.
public float4 sampleSurface(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    GeometryRecord record = geometryRecords[hit.record];
    if (!footprint.isAnisotropicOn(record))
        return sampleSurface(hit, surface, hit.distance * footprint.spread);

    return surface.tint * sampleAnisotropic(textures[BLOCK_ATLAS], record, hit.triangle, surface.uv, direction,
        hit.distance, footprint);
}

// Decides what a ray makes of the surfaces on its way. They come in no particular order, and some beyond the one that
// ends up stopping it.
public interface IHitFilter
{
    // Whether this surface stops the ray, so that nothing behind it matters.
    [mutating] bool stopsAt(SceneHit hit);
}

// Follows a ray to the closest surface that stops it, or any such surface with
// RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH.
public SceneHit traverse<F : IHitFilter>(inout RayQuery<RAY_FLAG_NONE> query, RayDesc ray, uint flags, uint mask,
                                         inout F filter)
{
    query.TraceRayInline(scene, flags, mask, ray);
    while (query.Proceed())
    {
        SceneHit candidate;
        candidate.distance = query.CandidateTriangleRayT();
        candidate.record = query.CandidateInstanceID() + query.CandidateGeometryIndex();
        candidate.triangle = query.CandidatePrimitiveIndex();
        candidate.barycentrics = query.CandidateTriangleBarycentrics();
        if (filter.stopsAt(candidate))
            query.CommitNonOpaqueTriangleHit();
    }

    if (query.CommittedStatus() != COMMITTED_TRIANGLE_HIT)
        return SceneHit.none();

    SceneHit hit;
    hit.distance = query.CommittedRayT();
    hit.record = query.CommittedInstanceID() + query.CommittedGeometryIndex();
    hit.triangle = query.CommittedPrimitiveIndex();
    hit.barycentrics = query.CommittedTriangleBarycentrics();
    return hit;
}

// Lets a ray through the holes in textures. Not for translucent surfaces.
struct CutoutFilter : IHitFilter
{
    float3 direction;
    RayFootprint footprint;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        return hit.isSolid(direction, footprint);
    }
};

// The same for rays without a width. They know the mip level beforehand, which spares them the corners' positions.
struct SharpCutoutFilter : IHitFilter
{
    [mutating]
    bool stopsAt(SceneHit hit)
    {
        return hit.isSolid();
    }
};

// The same, and remembers the nearest water surface, and how far away the nearest translucent surface of any kind is.
struct WaterFilter : IHitFilter
{
    CutoutFilter cutout;
    SceneHit water = SceneHit.none();
    float waterMaskDistance = MAX_DISTANCE;
    float translucentDistance = MAX_DISTANCE;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        if (hit.hasFlag(FLAG_WATER_MASK))
        {
            waterMaskDistance = min(waterMaskDistance, hit.distance);
            return false;
        }
        if (!hit.isTranslucent())
            return cutout.stopsAt(hit);

        translucentDistance = min(translucentDistance, hit.distance);
        if (hit.distance < water.distance && isWater(hit.translucentBlock()))
            water = hit;
        return false;
    }
};

// Finds the closest opaque surface, no farther away than `reach`.
public SceneHit trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint mask,
                      RayFootprint footprint, float reach = MAX_DISTANCE)
{
    RayDesc ray = { origin, 0, direction, reach };
    CutoutFilter filter = { direction, footprint };
    return traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);
}

// The same for camera rays, with the nearest water on the way there or behind it. `translucentDistance` is how far
// away the nearest translucent surface on the way there is, whether it shows or not, and 0 if there is none.
public SceneHit traceWithWater(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                               RayFootprint footprint, out SceneHit water, out float translucentDistance)
{
    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    WaterFilter filter = { { direction, footprint } };
    SceneHit hit = traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, MASK_OPAQUE | MASK_TRANSLUCENT, filter);
    water = filter.water.distance > filter.waterMaskDistance ? SceneHit.none() : filter.water;
    // The ray may have come by some behind the surface before it found that.
    translucentDistance = filter.translucentDistance < hit.distance ? max(filter.translucentDistance, 1e-3) : 0;
    return hit;
}

// Whether anything opaque is closer than `distance`. Ends at whatever the ray meets first, which makes it cheaper than
// trace.
public bool isOccluded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance, uint mask)
{
    if (distance <= 0)
        return false;

    RayDesc ray = { origin, 0, direction, distance };
    SharpCutoutFilter filter = {};
    return traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter).exists();
}
