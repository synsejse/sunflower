// The scene as rays see it, for the passes that trace. Their images start at binding 4.
module tracing;
import terrain;

// SceneBindings binds these.
[[vk::binding(1)]] public RaytracingAccelerationStructure scene;
[[vk::binding(2)]] public StructuredBuffer<GeometryRecord> geometryRecords;
// TextureTable fills the slots that geometryRecords refer to.
[[vk::binding(3)]] public Sampler2D<float4> textures[];

public static const float MAX_DISTANCE = 4096;
// Vanilla's alpha thresholds.
static const float CUTOUT_ALPHA = 0.5;
static const float DYNAMIC_CUTOUT_ALPHA = 0.1;
static const float TRANSLUCENT_ALPHA = 0.1;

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
    return textures[slot].SampleLevel(surface.uv, log2(max(texels, 1))) * surface.tint;
}

// A shader passes the same RayQuery variable for all of its rays, because on RADV each further one slows the whole
// shader. `translucent` receives the nearest translucent surface on the way, if the mask includes them; it doesn't stop
// the ray.
public void trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint flags, uint mask,
                  float spread, out SceneHit hit, out SceneHit translucent)
{
    hit = {};
    hit.distance = MAX_DISTANCE;
    translucent = hit;

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    query.TraceRayInline(scene, flags | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, ray);
    while (query.Proceed())
    {
        SceneHit candidate;
        candidate.distance = query.CandidateTriangleRayT();
        candidate.record = query.CandidateInstanceID() + query.CandidateGeometryIndex();
        candidate.triangle = query.CandidatePrimitiveIndex();
        candidate.barycentrics = query.CandidateTriangleBarycentrics();

        GeometryRecord record = geometryRecords[candidate.record];
        float alpha = sampleSurface(candidate, candidate.surface(direction), candidate.distance * spread).a;
        float cutoutAlpha = (record.flags & FLAG_DYNAMIC) != 0 ? DYNAMIC_CUTOUT_ALPHA : CUTOUT_ALPHA;

        if (record.layer == LAYER_TRANSLUCENT)
        {
            if (alpha >= TRANSLUCENT_ALPHA && candidate.distance < translucent.distance)
                translucent = candidate;
        }
        else if (alpha >= cutoutAlpha)
        {
            query.CommitNonOpaqueTriangleHit();
        }
    }

    if (query.CommittedStatus() == COMMITTED_TRIANGLE_HIT)
    {
        hit.distance = query.CommittedRayT();
        hit.record = query.CommittedInstanceID() + query.CommittedGeometryIndex();
        hit.triangle = query.CommittedPrimitiveIndex();
        hit.barycentrics = query.CommittedTriangleBarycentrics();
    }
}
