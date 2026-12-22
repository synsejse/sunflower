// DebugView.WIREFRAME: the triangles that the BLASes are built of, where the camera sees them, over their textures.
// Joined faces show as the rectangles of greedy_mesh.slang, before originalFace finds vanilla's face in them.
import common.frame;
import geometry.greedy_mesh;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;

[[vk::binding(0, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;
[[vk::binding(1, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;

static const float3 SKY_COLOR = float3(0.025, 0.035, 0.055);
// Of the edges of joined faces, which WireframeScenes and DistantTerrainScenes count, and of all others.
static const float3 JOINED_COLOR = float3(0.05, 0.95, 1);
static const float3 EDGE_COLOR = 1;
// How much of the texture stays under the lines.
static const float TEXTURE_SHARE = 0.55;
// In pixels from an edge: where a line begins to fade, and where it ends.
static const float LINE_CORE = 0.65;
static const float LINE_END = 1.55;
// The radius in pixels of the circle inside a triangle below which its lines fade, as they would fill it.
static const float FULL_LINE_RADIUS = 3;

// Keep the gaps in cutout textures. Glass and water show their own mesh, including the clear parts.
struct WireframeFilter : IHitFilter
{
    float3 direction;
    RayFootprint footprint;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        if (hit.hasFlag(FLAG_WATER_MASK))
            return false;
        return hit.isTranslucent() || hit.isSolid(direction, footprint);
    }
};

// The vertices of a triangle of the BLAS, which for joined faces are corners of their rectangle. The indices that it
// was built with are gone by now.
uint3 triangleVertices(GeometryRecord record, uint triangle, out bool isJoined)
{
    isJoined = false;
    if (all(record.faceMap == 0))
        return vertexIndices(record, triangle);

    GreedyQuad quad = GreedyQuad(record.faceMap, triangle / 2);
    isJoined = quad.isJoined();
    if (!isJoined)
        return vertexIndices(record, quad.face() * 2 + (triangle & 1));

    uint4 corners = quad.corners();
    return record.firstVertex + ((triangle & 1) == 0 ? corners.xyz : corners.zwx);
}

// Homogeneous coordinates relative to the pixel center keep edges straight even with a corner behind the eye.
float3 project(float3 position, float2 center)
{
    float4 clip = mul(frame.worldToClip, float4(position, 1));
    return float3((clip.xy - center * clip.w) * (0.5 * float2(frame.size)), clip.w);
}

// How much of a pixel the lines along the three projected edges cover. A silhouette only gets the inside half of a
// line. The radius of the circle inside the triangle is twice its area divided by its perimeter.
float edgeCoverage(float3 a, float3 b, float3 c)
{
    float3 ab = cross(a, b);
    float3 bc = cross(b, c);
    float3 ca = cross(c, a);
    float3 lengths = float3(length(ab.xy), length(bc.xy), length(ca.xy));
    float3 distances = abs(float3(ab.z, bc.z, ca.z)) / max(lengths, 1e-8);
    float nearest = min(distances.x, min(distances.y, distances.z));
    float perimeter = dot(lengths, abs(float3(c.z, a.z, b.z)));
    float radius = abs(dot(ab, c)) / max(perimeter, 1e-8);
    return (1 - smoothstep(LINE_CORE, LINE_END, nearest)) * smoothstep(0, FULL_LINE_RADIUS, radius);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float3 direction = steadyCameraRay(pixel);
    RayDesc ray = { frame.eye, 0, direction, MAX_DISTANCE };
    RayQuery<RAY_FLAG_NONE> query;
    RayFootprint footprint = RayFootprint.cone(direction, frame.pixelSpread);
    WireframeFilter filter = { direction, footprint };
    SceneHit hit = traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, MASK_OPAQUE | MASK_TRANSLUCENT, filter);
    if (!hit.exists())
    {
        debugOutput[pixel] = float4(SKY_COLOR, 1);
        depthOutput[pixel] = 0;
        return;
    }

    GeometryRecord record = geometryRecords[hit.record];
    bool isJoined;
    uint3 indices = triangleVertices(record, hit.triangle, isJoined);
    uint3 offsets = indices * (record.hasFlag(FLAG_DYNAMIC) ? DYNAMIC_VERTEX_WORDS : TERRAIN_VERTEX_WORDS);
    uint* words = bit_cast<uint*>(record.vertexBuffer);
    float2 center = pixelUv(pixel) * 2 - 1;
    float3 a = project(record.origin + loadVertex(words + offsets.x).position, center);
    float3 b = project(record.origin + loadVertex(words + offsets.y).position, center);
    float3 c = project(record.origin + loadVertex(words + offsets.z).position, center);

    SceneHit face = originalFace(hit);
    Surface surface = face.surface(direction);
    float3 color = sampleSurface(face, surface, direction, footprint).rgb;
    float3 edge = isJoined ? JOINED_COLOR : EDGE_COLOR;
    debugOutput[pixel] = float4(lerp(color * TEXTURE_SHARE, edge, edgeCoverage(a, b, c)), 1);
    float4 clip = mul(frame.worldToClip, float4(surface.position, 1));
    depthOutput[pixel] = clip.z / clip.w;
}
