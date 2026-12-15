// Finds the surface behind a ray hit: terrain in vanilla's own vertex buffers, everything else in DynamicMesh's.
module terrain;

// The order of ChunkSectionLayer.
public static const uint LAYER_SOLID = 0;
public static const uint LAYER_CUTOUT = 1;
public static const uint LAYER_TRANSLUCENT = 2;

// Instance masks, mirrored in TlasBuilder.
public static const uint MASK_OPAQUE = 1;
public static const uint MASK_TRANSLUCENT = 2;
public static const uint MASK_SHADOW_ONLY = 4;

// GeometryRecord.flags, mirrored in DynamicMaterial. Terrain has none.
public static const uint FLAG_DYNAMIC = 1;
public static const uint FLAG_TWO_SIDED = 2;
public static const uint FLAG_UNLIT = 4;
public static const uint FLAG_ADDITIVE = 8;

// DefaultVertexFormat.BLOCK: float3 position, RGBA8 tint, float2 uv, 2x int16 block and sky light. The upper bytes of
// those two are free, and TranslucentMaterials writes what water and glass are made of there.
static const uint TERRAIN_VERTEX_WORDS = 7;
// The same plus a snorm8x4 normal, written by DynamicVertexConsumer. All zero means the triangle's own normal; a
// nonzero w means it is already right for any viewer.
static const uint DYNAMIC_VERTEX_WORDS = 8;
static const uint DYNAMIC_NORMAL_WORD = 7;

// One per BLAS geometry, 48 bytes, written by TlasBuilder.putRecord.
public struct GeometryRecord
{
    public uint2 vertexBuffer;
    // float3 per vertex, relative to last frame's camera. 0 for terrain, which doesn't move.
    public uint2 prevPositionBuffer;
    // Relative to the camera: the section's corner, 0 for dynamic geometry.
    public float3 origin;
    public uint firstVertex;
    public uint layer;
    // Into textures[].
    public uint textureIndex;
    public uint flags;
    uint padding;
};

public struct Surface
{
    // Relative to the camera.
    public float3 position;
    // For shading, on the side the ray came from.
    public float3 normal;
    // The triangle's own, on the same side.
    public float3 geometricNormal;
    public float2 uv;
    public float4 tint;
    public float blockLight;
    public float skyLight;
    // UV distance per block, to pick a mip level.
    public float uvDensity;

    // --- Milestone #3 ---
    // MATERIAL_* in water_glass.slang, 0 for everything that isn't a translucent block.
    public uint material;
    // Which neighbours of a glass block are the same glass, see connectedUv in water_glass.slang.
    public uint connections;
    // The end of a glass pane that another pane continues.
    public bool isCovered;
    // Relative to the section's corner.
    public float3 sectionPosition;
    // The middle of the part of the texture that the quad shows.
    public float2 spriteMiddle;
};

// --- Milestone #3 ---
// The upper bytes of a light word, mirrored in TranslucentMaterials.
static const uint TAG_MATERIAL_SHIFT = 8;
static const uint TAG_MATERIAL_MASK = 0xF;
static const uint TAG_COVERED_SHIFT = 12;
static const uint TAG_CONNECTIONS_SHIFT = 24;
static const uint LIGHT_WORD = 6;

struct Vertex
{
    float3 position;
    float4 tint;
    float2 uv;
    float2 light;
};

Vertex loadVertex(uint* words)
{
    Vertex vertex;
    vertex.position = asfloat(uint3(words[0], words[1], words[2]));
    vertex.tint = unpackUnorm4x8ToFloat(words[3]);
    vertex.uv = asfloat(uint2(words[4], words[5]));
    // Levels times 16, so 240 is full light.
    vertex.light = float2(words[LIGHT_WORD] & 0xFF, words[LIGHT_WORD] >> 16 & 0xFF) / 240;
    return vertex;
}

uint3 vertexIndices(GeometryRecord record, uint triangle)
{
    if ((record.flags & FLAG_DYNAMIC) != 0)
        return record.firstVertex + triangle * 3 + uint3(0, 1, 2);

    // The same order as QuadIndexBuffer.
    uint3 corners = (triangle & 1) == 0 ? uint3(0, 1, 2) : uint3(2, 3, 0);
    return record.firstVertex + triangle / 2 * 4 + corners;
}

// --- Milestone #3 ---
// Surface.material without the rest of it.
public uint loadMaterial(GeometryRecord record, uint triangle)
{
    if ((record.flags & FLAG_DYNAMIC) != 0)
        return 0;

    uint* words = bit_cast<uint*>(record.vertexBuffer);
    uint word = words[vertexIndices(record, triangle).x * TERRAIN_VERTEX_WORDS + LIGHT_WORD];
    return word >> TAG_MATERIAL_SHIFT & TAG_MATERIAL_MASK;
}

public Surface loadSurface(GeometryRecord record, uint triangle, float2 barycentrics, float3 rayDirection)
{
    bool isDynamic = (record.flags & FLAG_DYNAMIC) != 0;
    uint3 offsets = vertexIndices(record, triangle) * (isDynamic ? DYNAMIC_VERTEX_WORDS : TERRAIN_VERTEX_WORDS);
    uint* words = bit_cast<uint*>(record.vertexBuffer);
    Vertex a = loadVertex(words + offsets.x);
    Vertex b = loadVertex(words + offsets.y);
    Vertex c = loadVertex(words + offsets.z);
    float3 weights = float3(1 - barycentrics.x - barycentrics.y, barycentrics);

    float3 ab = b.position - a.position;
    float3 ac = c.position - a.position;
    float3 areaNormal = cross(ab, ac);
    float2 uvAb = b.uv - a.uv;
    float2 uvAc = c.uv - a.uv;

    Surface surface;
    surface.position = record.origin + a.position + ab * barycentrics.x + ac * barycentrics.y;
    surface.geometricNormal = normalize(areaNormal);
    surface.normal = surface.geometricNormal;
    surface.uv = a.uv * weights.x + b.uv * weights.y + c.uv * weights.z;
    surface.tint = a.tint * weights.x + b.tint * weights.y + c.tint * weights.z;
    // Rounding can take the sum past full light, which powers of the rest of it don't survive.
    float2 light = saturate(a.light * weights.x + b.light * weights.y + c.light * weights.z);
    surface.blockLight = light.x;
    surface.skyLight = light.y;
    surface.uvDensity = sqrt(abs(uvAb.x * uvAc.y - uvAb.y * uvAc.x) / length(areaNormal));

    // --- Milestone #3 ---
    uint tags = isDynamic ? 0 : words[offsets.x + LIGHT_WORD];
    surface.material = tags >> TAG_MATERIAL_SHIFT & TAG_MATERIAL_MASK;
    surface.connections = tags >> TAG_CONNECTIONS_SHIFT;
    surface.isCovered = (tags >> TAG_COVERED_SHIFT & 1) != 0;
    surface.sectionPosition = surface.position - record.origin;
    // Both triangles of a quad run from one of its corners to the opposite one, see vertexIndices.
    surface.spriteMiddle = (a.uv + c.uv) * 0.5;

    if (!isDynamic)
        return surface;

    float4 vertexNormal = unpackSnorm4x8ToFloat(words[offsets.x + DYNAMIC_NORMAL_WORD]) * weights.x
        + unpackSnorm4x8ToFloat(words[offsets.y + DYNAMIC_NORMAL_WORD]) * weights.y
        + unpackSnorm4x8ToFloat(words[offsets.z + DYNAMIC_NORMAL_WORD]) * weights.z;
    if (dot(vertexNormal.xyz, vertexNormal.xyz) > 1e-4)
        surface.normal = normalize(vertexNormal.xyz);

    if ((record.flags & FLAG_TWO_SIDED) != 0 && dot(surface.geometricNormal, rayDirection) > 0)
    {
        surface.geometricNormal = -surface.geometricNormal;
        if (vertexNormal.w == 0)
            surface.normal = -surface.normal;
    }
    return surface;
}

// Where the surface point at `position` was last frame, relative to last frame's camera. `cameraDelta` is how far the
// camera has moved since.
public float3 loadPrevPosition(GeometryRecord record, uint triangle, float2 barycentrics, float3 position,
                               float3 cameraDelta)
{
    if (all(record.prevPositionBuffer == 0))
        return position + cameraDelta;

    uint3 offsets = vertexIndices(record, triangle) * 3;
    float* positions = bit_cast<float*>(record.prevPositionBuffer);
    float3 a = float3(positions[offsets.x], positions[offsets.x + 1], positions[offsets.x + 2]);
    float3 b = float3(positions[offsets.y], positions[offsets.y + 1], positions[offsets.y + 2]);
    float3 c = float3(positions[offsets.z], positions[offsets.z + 1], positions[offsets.z + 2]);
    return a + (b - a) * barycentrics.x + (c - a) * barycentrics.y;
}
