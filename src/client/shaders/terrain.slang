// Finds the surface behind a ray hit in vanilla's own vertex buffers.
module terrain;

// The order of ChunkSectionLayer.
public static const uint LAYER_SOLID = 0;
public static const uint LAYER_CUTOUT = 1;
public static const uint LAYER_TRANSLUCENT = 2;

// Instance masks, mirrored in TlasBuilder.
public static const uint MASK_OPAQUE = 1;
public static const uint MASK_TRANSLUCENT = 2;

// DefaultVertexFormat.BLOCK: float3 position, RGBA8 tint, float2 uv, 2x int16 block and sky light.
static const uint VERTEX_WORDS = 7;

// One per BLAS geometry, written by TlasBuilder.
public struct GeometryRecord
{
    public uint2 vertexBuffer;
    public uint layer;
    uint padding;
    // Section origin relative to the camera.
    public float3 origin;
    public uint firstVertex;
};

public struct Surface
{
    // Relative to the camera.
    public float3 position;
    // Geometric, on the front side.
    public float3 normal;
    public float2 uv;
    public float4 tint;
    public float blockLight;
    public float skyLight;
    // UV distance per block, to pick a mip level.
    public float uvDensity;
};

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
    vertex.light = float2(words[6] & 0xFFFF, words[6] >> 16) / 240;
    return vertex;
}

public Surface loadSurface(GeometryRecord record, uint triangle, float2 barycentrics)
{
    // The same order as QuadIndexBuffer.
    uint3 corners = (triangle & 1) == 0 ? uint3(0, 1, 2) : uint3(2, 3, 0);
    uint3 offsets = (record.firstVertex + triangle / 2 * 4 + corners) * VERTEX_WORDS;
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
    surface.normal = normalize(areaNormal);
    surface.uv = a.uv * weights.x + b.uv * weights.y + c.uv * weights.z;
    surface.tint = a.tint * weights.x + b.tint * weights.y + c.tint * weights.z;
    float2 light = a.light * weights.x + b.light * weights.y + c.light * weights.z;
    surface.blockLight = light.x;
    surface.skyLight = light.y;
    surface.uvDensity = sqrt(abs(uvAb.x * uvAc.y - uvAb.y * uvAc.x) / length(areaNormal));
    return surface;
}
