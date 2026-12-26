// The scene as rays see it, for the passes that trace.
//
// A shader passes the same RayQuery variable for all of its rays, because on RADV each further one slows the whole
// shader.
module ray_traversal;
import common.frame;
import geometry.greedy_mesh;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import material.surface_material;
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
// Less of the light than this left after foliage counts as none, so that rays stop in dense canopies.
public static const float MIN_TRANSMISSION = 1.0 / 256;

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

    // For what is looked at, with the details that no other ray needs.
    public Surface viewedSurface(float3 rayDirection)
    {
        Surface surface = surface(rayDirection);
        addFringe(geometryRecords[record], triangle, barycentrics, surface);
        return surface;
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

    // Whether this is a flame of terrain, which gives light and casts no shadow. Those of entities are FLAG_SHADOWLESS.
    public bool isFlame(float3 rayDirection)
    {
        switch (loadMaterial(geometryRecords[record], triangle))
        {
        case SurfaceMaterial::Fire:
        case SurfaceMaterial::SoulFire:
            return true;
        case SurfaceMaterial::Campfire:
        case SurfaceMaterial::SoulCampfire:
            // The flames stand diagonally on the logs.
            return all(abs(surface(rayDirection).geometricNormal.xz) > 0.5);
        default:
            return false;
        }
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
        CutoutPoint point = CutoutPoint(geometry, triangle, barycentrics);
        return isSolid(sampleTexel(geometry.textureIndex, point.uv).a * point.alpha);
    }

    // For rays that cover as much as `footprint` says, so that the holes blur with the distance.
    public bool isSolid(float3 direction, RayFootprint footprint)
    {
        GeometryRecord geometry = geometryRecords[record];
        CutoutPoint point = CutoutPoint(geometry, triangle, barycentrics);
        float alpha = sampleFiltered(textures[NonUniformResourceIndex(geometry.textureIndex)], point.mapping(),
            point.uv, direction, distance, footprint).a;
        return isSolid(alpha * point.alpha);
    }
};

// The texel around a UV.
float4 sampleTexel(uint textureIndex, float2 uv)
{
    uint slot = NonUniformResourceIndex(textureIndex);
    uint width, height, levels;
    textures[slot].GetDimensions(0, width, height, levels);
    float2 size = float2(width, height);
    return textures[slot].SampleLevel((floor(uv * size) + 0.5) / size, 0);
}

// Texture times vertex colour.
public float4 sampleSurface(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    uint slot = NonUniformResourceIndex(geometryRecords[hit.record].textureIndex);
    return surface.tint
        * sampleFiltered(textures[slot], surface.mapping, connectedUv(surface), direction, hit.distance, footprint);
}

// The same for a ray without a width.
public float4 sampleSurface(SceneHit hit, Surface surface)
{
    return surface.tint * sampleTexel(geometryRecords[hit.record].textureIndex, connectedUv(surface));
}

// Of a box from `low` to `high`, in texels from the first of four, the share that lies in each of them.
float4 texelShares(float low, float high)
{
    float4 edges = float4(0, 1, 2, 3);
    return (saturate(high - edges) - saturate(low - edges)) / (high - low);
}

// The share of the box that the texture covers among the 2×2 texels around a corner. Gather returns the bottom row
// left to right, then the top row right to left.
float coveredAround(float2 corner, float2 x, float2 y, float vertexAlpha)
{
    float4 texels = textures[BLOCK_ATLAS].GatherAlpha(corner);
    float4 covered = select(texels * vertexAlpha >= CUTOUT_ALPHA, 1.0, 0.0);
    return dot(covered, x.xyyx * y.yyxx);
}

// What waving foliage lets through of a beam toward the sun's disc: the share of its footprint that the texture
// leaves open, which is what alpha tests would average to over the beam. All or nothing, the small holes would flicker
// as the leaves move. `beamWidth` is the width where the beam starts, in blocks. The disc widens it with the
// distance, as a ray cone (Akenine-Möller et al., "Improved Shader and Texture Level of Detail Using Ray Cones").
public float foliageTransmission(SceneHit hit, Surface surface, float3 direction, float beamWidth)
{
    // Close up, two texels keep the shadow of a small hole from snapping between them. Four gathers cover three.
    static const float MIN_WIDTH_TEXELS = 2;
    static const float MAX_WIDTH_TEXELS = 3;

    uint width, height, levels;
    textures[BLOCK_ATLAS].GetDimensions(0, width, height, levels);
    float2 size = float2(width, height);

    // At a grazing angle the beam covers more of the leaf: a square of the area of that ellipse.
    float footprint = length(float2(beamWidth, 2 * frame.sunRadius * hit.distance))
        * rsqrt(max(abs(dot(surface.geometricNormal, direction)), 1e-4));
    float radius = 0.5 * clamp(footprint * length(surface.mapping.uGrowth) * size.x, MIN_WIDTH_TEXELS,
        MAX_WIDTH_TEXELS);

    // Only the texels of the sharpest level tell the area of the holes: vanilla scales the alpha of the smaller ones
    // to keep the outcome of the threshold. The box ends at the sprite, as its neighbours in the atlas aren't on it.
    float2 center = surface.uv * size;
    float2 first = floor(center - 0.5) - 1;
    float2 low = max(center - radius, (surface.mapping.uvMiddle - surface.mapping.uvExtent) * size) - first;
    float2 high = min(center + radius, (surface.mapping.uvMiddle + surface.mapping.uvExtent) * size) - first;
    if (any(high <= low))
        return hit.isSolid() ? 0 : 1;

    float4 x = texelShares(low.x, high.x);
    float4 y = texelShares(low.y, high.y);
    float alpha = surface.tint.a;
    // Exactly 1 where nothing covers the box.
    return saturate(1 - coveredAround((first + float2(1, 1)) / size, x.xy, y.xy, alpha)
                      - coveredAround((first + float2(3, 1)) / size, x.zw, y.xy, alpha)
                      - coveredAround((first + float2(1, 3)) / size, x.xy, y.zw, alpha)
                      - coveredAround((first + float2(3, 3)) / size, x.zw, y.zw, alpha));
}

// Decides what a ray makes of the surfaces on its way. They come in no particular order, and some beyond the one that
// ends up stopping it.
public interface IHitFilter
{
    // Whether this surface stops the ray, so that nothing behind it matters. `hit` is on vanilla's face, also where
    // faces are joined, so that its vertices, texture and material are those of its block.
    [mutating] bool stopsAt(SceneHit hit);
}

// The face of vanilla's that a hit on a layer with joined faces lies in, see greedy_mesh.slang. traverse returns the
// triangle of the BLAS, so rays that shade what they hit ask for the face, and all others spare themselves the face
// map.
public SceneHit originalFace(SceneHit hit)
{
    if (!hit.exists())
        return hit;
    uint2 faceMap = geometryRecords[hit.record].faceMap;
    if (all(faceMap == 0))
        return hit;

    hit.triangle = GreedyQuad(faceMap, hit.triangle / 2).originalTriangle(hit.triangle & 1, hit.barycentrics);
    return hit;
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
        if (filter.stopsAt(originalFace(candidate)))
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

// The same for shadow rays without a width, which flames let through. They know the mip level beforehand, which spares
// them the corners' positions.
struct ShadowFilter : IHitFilter
{
    float3 direction;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        return hit.isSolid() && !hit.isFlame(direction);
    }
};

// Keeps a ray behind a water surface from finding the same surface again.
public static const float TURN_BIAS = 1e-3;

// A reflected or refracted ray needs a layer search only if something translucent precedes the opaque hit.
struct TurnFilter : IHitFilter
{
    CutoutFilter cutout;
    float nearest = MAX_DISTANCE;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        // The layer decides which hits stop the camera ray, even for an unlit cutout under MASK_TRANSLUCENT.
        if (!hit.isTranslucent())
            return cutout.stopsAt(hit);
        if (hit.distance >= TURN_BIAS)
            nearest = min(nearest, hit.distance);
        return false;
    }
};

// The camera ray remembers the nearest water surface and how close any other translucent surface comes.
struct WaterFilter : IHitFilter
{
    CutoutFilter cutout;
    SceneHit water = SceneHit.none();
    float waterMaskDistance = MAX_DISTANCE;
    float otherDistance = MAX_DISTANCE;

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

        if (hit.distance < water.distance && isWater(hit.translucentBlock()))
        {
            otherDistance = min(otherDistance, water.distance);
            water = hit;
        }
        else
            otherDistance = min(otherDistance, hit.distance);
        return false;
    }
};

// Finds the closest opaque surface, no farther away than `reach`.
public SceneHit trace(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint mask,
                      RayFootprint footprint, float reach = MAX_DISTANCE)
{
    RayDesc ray = { origin, 0, direction, reach };
    CutoutFilter filter = { direction, footprint };
    return originalFace(traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter));
}

// The camera ray and the nearest water on its way. The other layers need a separate ray only if they can
// precede or overlap the water. A boat can mask that water, but not any other sort of layer.
public SceneHit traceWithWater(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                               RayFootprint footprint, out SceneHit water, out float translucentDistance,
                               out bool waterFirst)
{
    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    WaterFilter filter = { { direction, footprint } };
    SceneHit hit = traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, MASK_OPAQUE | MASK_TRANSLUCENT, filter);
    water = filter.water.distance > filter.waterMaskDistance ? SceneHit.none() : filter.water;
    waterFirst = water.distance + TURN_BIAS < filter.otherDistance;
    float nearest = min(filter.water.distance, filter.otherDistance);
    translucentDistance = nearest < hit.distance ? max(nearest, TURN_BIAS) : 0;
    return originalFace(hit);
}

public SceneHit traceBeyondTurn(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction,
                                RayFootprint footprint, out bool clearBehind, uint extraMask = 0)
{
    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    TurnFilter filter = { { direction, footprint } };
    uint mask = MASK_OPAQUE | MASK_TRANSLUCENT | extraMask;
    SceneHit hit = traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);
    clearBehind = filter.nearest == MAX_DISTANCE || filter.nearest > hit.distance + TURN_BIAS;
    return originalFace(hit);
}

// In TRANSLUCENT_ADD until translucency_pass.slang. Negative alpha means water alone. Its exact distance
// is in REFRACTION.w. Store both indices losslessly in the positive, normal, finite bit patterns of a half.
// Larger indices take the ordinary layer search. Only the two barycentric weights round to half precision.
static const uint FIRST_NORMAL = 0x0400;
static const uint NORMAL_COUNT = 0x7c00 - FIRST_NORMAL;

public float4 waterLayer(SceneHit water, float fallbackDistance)
{
    if (water.record >= NORMAL_COUNT || water.triangle >= NORMAL_COUNT)
        return float4(0, 0, 0, fallbackDistance);
    return float4(water.barycentrics, f16tof32(water.triangle + FIRST_NORMAL), -f16tof32(water.record + FIRST_NORMAL));
}

public SceneHit waterHit(float4 layer, float distance)
{
    return { distance, f32tof16(-layer.w) - FIRST_NORMAL, f32tof16(layer.z) - FIRST_NORMAL, layer.xy };
}

// Whether anything that blocks light is closer than `distance`. Ends at whatever the ray meets first, which makes it
// cheaper than trace.
public bool isOccluded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance, uint mask)
{
    if (distance <= 0)
        return false;

    RayDesc ray = { origin, 0, direction, distance };
    ShadowFilter filter = { direction };
    return traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter).exists();
}
