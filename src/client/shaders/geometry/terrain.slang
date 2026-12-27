// Finds the surface behind a ray hit in vanilla sections, distant tiles or dynamic meshes.
module terrain;
import common.noise;
import geometry.vertex_light_word;
import material.surface_material;

// In the order of ChunkSectionLayer, whose others are opaque.
public static const uint LAYER_TRANSLUCENT = 2;

// Instance masks, mirrored in TlasBuilder.
public static const uint MASK_OPAQUE = 1;
public static const uint MASK_TRANSLUCENT = 2;
// What is there but not in view: the player whose eyes the camera looks through, and what is behind the camera.
public static const uint MASK_OUT_OF_VIEW = 4;
// The player's own hands, which are smaller and closer to the eye than they look. Only for hand_pass.slang.
public static const uint MASK_HAND = 8;
public static const uint MASK_HAND_TRANSLUCENT = 16;
// All that stops light, for every ray but those from the camera.
public static const uint MASK_SOLID = MASK_OPAQUE | MASK_OUT_OF_VIEW;

// GeometryRecord.flags, mirrored in GeometryFlags.java. Terrain has none but FLAG_WAVING.
public static const uint FLAG_DYNAMIC = 1;
public static const uint FLAG_TWO_SIDED = 2;
public static const uint FLAG_UNLIT = 4;
public static const uint FLAG_ADDITIVE = 8;
// Foliage that wind moves, see waving_update_pass.slang.
public static const uint FLAG_WAVING = 16;
// The player's own hands and what they hold.
public static const uint FLAG_HAND = 32;
public static const uint FLAG_END_PORTAL = 1 << 16;
// Invisible itself, but hides translucent surfaces behind it: the water inside of a boat.
public static const uint FLAG_WATER_MASK = 1 << 17;
// Drops of water, which look like weather.slang's rain whatever color their texture has.
public static const uint FLAG_WATER_DROP = 1 << 18;
// Bolts of lightning, which are far brighter than vanilla's colors can be.
public static const uint FLAG_LIGHTNING = 1 << 19;
// Flames, beams, particles and see-through parts of entities, which don't block any light.
public static const uint FLAG_SHADOWLESS = 1 << 20;

// Off the surface, for rays that start on it.
public static const float ORIGIN_BIAS = 1e-3;

// DefaultVertexFormat.BLOCK: float3 position, RGBA8 tint, float2 uv, and what vertex_light_word.slang describes.
public static const uint TERRAIN_VERTEX_WORDS = 7;
// The same plus a snorm8x4 normal, written by DynamicVertexConsumer. All zero means the triangle's own normal; a
// nonzero w means it is already right for any viewer.
public static const uint DYNAMIC_VERTEX_WORDS = 8;
static const uint DYNAMIC_NORMAL_WORD = 7;
static const uint TINT_WORD = 3;
static const uint UV_WORD = 4;
static const uint LIGHT_WORD = 6;
// How far the grass of a grass block hangs down its sides in vanilla's texture.
static const float FRINGE_HEIGHT = 3 / 16.0;

// One per BLAS geometry, 64 bytes, written by TlasBuilder.putRecord.
public struct GeometryRecord
{
    public uint2 vertexBuffer;
    // float3 per vertex, relative to last frame's camera, or to the section's corner with FLAG_WAVING. 0 for terrain
    // that doesn't move.
    public uint2 prevPositionBuffer;
    // Relative to the camera: the section's corner, 0 for dynamic geometry.
    public float3 origin;
    public uint firstVertex;
    public uint layer;
    // Into textures[].
    public uint textureIndex;
    public uint flags;
    // The material of the whole geometry when materialBuffer is 0. Otherwise 16-bit IDs per quad: those that
    // SectionMaterialBuffer writes for a full-detail layer with several materials, and DistantMesher's.
    SurfaceMaterial material;
    uint2 materialBuffer;
    // The face map of greedy_mesh.slang for a layer with joined faces, 0 if every quad has its own triangles.
    public uint2 faceMap;

    public bool hasFlag(uint flag)
    {
        return (flags & flag) != 0;
    }
};

// Where a ray in this direction has to start to not hit the surface itself. Vertex normals and fixed ones may face a
// light when the triangle doesn't, so this can be either side of it.
public float3 rayOriginOn(float3 position, float3 geometricNormal, float3 direction)
{
    return position + geometricNormal * (dot(geometricNormal, direction) >= 0 ? ORIGIN_BIAS : -ORIGIN_BIAS);
}

// How a triangle maps its texture.
public struct TextureMapping
{
    // How much the UV grows per block along each axis, in the plane of the triangle.
    public float3 uGrowth;
    public float3 vGrowth;
    // Square to the plane, of any length.
    float3 areaNormal;
    // The middle of the quad's part of the texture, and how far that reaches from there.
    public float2 uvMiddle;
    public float2 uvExtent;

    __init(float3 ab, float3 ac, float2 uvA, float2 uvB, float2 uvC)
    {
        areaNormal = cross(ab, ac);
        // How much the weights of the second and the third corner grow.
        float3 towardsB = cross(ac, areaNormal) / dot(areaNormal, areaNormal);
        float3 towardsC = cross(areaNormal, ab) / dot(areaNormal, areaNormal);
        uGrowth = towardsB * (uvB.x - uvA.x) + towardsC * (uvC.x - uvA.x);
        vGrowth = towardsB * (uvB.y - uvA.y) + towardsC * (uvC.y - uvA.y);
        // The first and the last corner of either triangle lie across the quad from each other. Flowing water and lava
        // show a turned part of their texture, which reaches farther along the other diagonal.
        uvMiddle = (uvA + uvC) * 0.5;
        uvExtent = max(abs(uvC - uvMiddle), abs(uvB - uvMiddle));
    }

    // How far the UV moves where a ray does by `offset`. That is moved on along the ray to the triangle's plane, which
    // unlike the hit of a ray next to it stays finite up to the horizon.
    public float2 uvStep(float3 direction, float3 offset)
    {
        float3 step = offset - direction * (dot(areaNormal, offset) / dot(areaNormal, direction));
        return float2(dot(uGrowth, step), dot(vGrowth, step));
    }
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
    public TextureMapping mapping;
    // What vanilla draws over the texture, see entity_effects.slang. Terrain has none.
    public uint effects;
    // How much light a particle or the model of a block brings along, on top of blockLight.
    public float ownLight;
    // These are for translucent terrain only, see LightWord.
    public TranslucentBlock translucentBlock;
    public uint connections;
    public bool isCovered;
    // From 0 where water begins to fall to 1 a block below.
    public float fallen;
    // Relative to the section's corner.
    public float3 sectionPosition;
    // None for anything but solid and cutout terrain.
    public Foliage foliage;

    public float3 rayOrigin(float3 direction)
    {
        return rayOriginOn(position, geometricNormal, direction);
    }
};

public struct Vertex
{
    public float3 position;
    float4 tint;
    public float2 uv;
    LightWord word;
};

float3 loadPosition(uint* words)
{
    return asfloat(uint3(words[0], words[1], words[2]));
}

float4 loadTint(uint* words)
{
    return unpackUnorm4x8ToFloat(words[TINT_WORD]);
}

float2 loadUv(uint* words)
{
    return asfloat(uint2(words[UV_WORD], words[UV_WORD + 1]));
}

public Vertex loadVertex(uint* words)
{
    Vertex vertex;
    vertex.position = loadPosition(words);
    vertex.tint = loadTint(words);
    vertex.uv = loadUv(words);
    vertex.word = LightWord(words[LIGHT_WORD]);
    return vertex;
}

public uint3 vertexIndices(GeometryRecord record, uint triangle)
{
    if (record.hasFlag(FLAG_DYNAMIC))
        return record.firstVertex + triangle * 3 + uint3(0, 1, 2);

    // The same order as QuadIndexBuffer.
    uint3 corners = (triangle & 1) == 0 ? uint3(0, 1, 2) : uint3(2, 3, 0);
    return record.firstVertex + triangle / 2 * 4 + corners;
}

// Surface.translucentBlock without the rest of it.
public TranslucentBlock loadTranslucentBlock(GeometryRecord record, uint triangle)
{
    if (record.hasFlag(FLAG_DYNAMIC))
        return TranslucentBlock::None;

    uint* words = bit_cast<uint*>(record.vertexBuffer);
    return LightWord(words[vertexIndices(record, triangle).x * TERRAIN_VERTEX_WORDS + LIGHT_WORD]).translucentBlock;
}

// What it takes to tell whether a ray hits a triangle's texture or a hole in it. Rays ask that of many more triangles
// than they need a whole Surface of.
public struct CutoutPoint
{
    public float2 uv;
    // Of the vertex color.
    public float alpha;

    uint* a;
    uint* b;
    uint* c;

    public __init(GeometryRecord record, uint triangle, float2 barycentrics)
    {
        uint vertexWords = record.hasFlag(FLAG_DYNAMIC) ? DYNAMIC_VERTEX_WORDS : TERRAIN_VERTEX_WORDS;
        uint3 offsets = vertexIndices(record, triangle) * vertexWords;
        uint* words = bit_cast<uint*>(record.vertexBuffer);
        a = words + offsets.x;
        b = words + offsets.y;
        c = words + offsets.z;

        float3 weights = float3(1 - barycentrics.x - barycentrics.y, barycentrics);
        uv = loadUv(a) * weights.x + loadUv(b) * weights.y + loadUv(c) * weights.z;
        alpha = loadTint(a).a * weights.x + loadTint(b).a * weights.y + loadTint(c).a * weights.z;
    }

    // Only this takes the positions of the corners.
    public TextureMapping mapping()
    {
        float3 position = loadPosition(a);
        return TextureMapping(loadPosition(b) - position, loadPosition(c) - position, loadUv(a), loadUv(b), loadUv(c));
    }
};

public Surface loadSurface(GeometryRecord record, uint triangle, float2 barycentrics, float3 rayDirection)
{
    bool isDynamic = record.hasFlag(FLAG_DYNAMIC);
    uint3 offsets = vertexIndices(record, triangle) * (isDynamic ? DYNAMIC_VERTEX_WORDS : TERRAIN_VERTEX_WORDS);
    uint* words = bit_cast<uint*>(record.vertexBuffer);
    Vertex a = loadVertex(words + offsets.x);
    Vertex b = loadVertex(words + offsets.y);
    Vertex c = loadVertex(words + offsets.z);
    float3 weights = float3(1 - barycentrics.x - barycentrics.y, barycentrics);

    float3 ab = b.position - a.position;
    float3 ac = c.position - a.position;

    Surface surface;
    surface.position = record.origin + a.position + ab * barycentrics.x + ac * barycentrics.y;
    surface.geometricNormal = normalize(cross(ab, ac));
    surface.normal = surface.geometricNormal;
    surface.uv = a.uv * weights.x + b.uv * weights.y + c.uv * weights.z;
    surface.tint = a.tint * weights.x + b.tint * weights.y + c.tint * weights.z;
    // Rounding can take the sum past full light, which powers of the rest of it don't survive.
    float2 light = saturate(a.word.light * weights.x + b.word.light * weights.y + c.word.light * weights.z);
    surface.blockLight = light.x;
    surface.skyLight = light.y;
    surface.mapping = TextureMapping(ab, ac, a.uv, b.uv, c.uv);
    surface.effects = isDynamic ? a.word.effects : 0;
    surface.sectionPosition = surface.position - record.origin;
    bool isTranslucentTerrain = !isDynamic && record.layer == LAYER_TRANSLUCENT;
    surface.ownLight = isDynamic ? a.word.ownLight : isTranslucentTerrain ? 0 : a.word.modelLight;
    surface.translucentBlock = isTranslucentTerrain ? a.word.translucentBlock : TranslucentBlock::None;
    surface.connections = isTranslucentTerrain ? a.word.connections : 0;
    surface.isCovered = isTranslucentTerrain && a.word.isCovered;
    surface.fallen = isTranslucentTerrain
        ? dot(float3(a.word.hasFallen, b.word.hasFallen, c.word.hasFallen), weights)
        : 0;
    surface.foliage = isDynamic || isTranslucentTerrain ? Foliage::None : a.word.foliage;
    // The color is for the fringe alone, see addFringe.
    if (!isDynamic && !isTranslucentTerrain && a.word.hasFringe)
        surface.tint = 1;
    if (!isDynamic)
        return surface;

    float4 vertexNormal = unpackSnorm4x8ToFloat(words[offsets.x + DYNAMIC_NORMAL_WORD]) * weights.x
        + unpackSnorm4x8ToFloat(words[offsets.y + DYNAMIC_NORMAL_WORD]) * weights.y
        + unpackSnorm4x8ToFloat(words[offsets.z + DYNAMIC_NORMAL_WORD]) * weights.z;
    if (dot(vertexNormal.xyz, vertexNormal.xyz) > 1e-4)
        surface.normal = normalize(vertexNormal.xyz);
    if (vertexNormal.w != 0)
        surface.foliage = Foliage::Particle;

    if (record.hasFlag(FLAG_TWO_SIDED) && dot(surface.geometricNormal, rayDirection) > 0)
    {
        surface.geometricNormal = -surface.geometricNormal;
        // The quads of particles turn to the camera, but stand for something round.
        if (surface.foliage != Foliage::Particle)
            surface.normal = -surface.normal;
    }
    return surface;
}

// The upper edge of a distant grass block's side shows the top of the block, whose grass has the color of the biome.
// loadSurface leaves that out, as it takes registers that bounces of light and reflections would pay for: 1 ms of
// indirect light on a Radeon RX 9060 XT.
public void addFringe(GeometryRecord record, uint triangle, float2 barycentrics, inout Surface surface)
{
    if (record.hasFlag(FLAG_DYNAMIC) || record.layer == LAYER_TRANSLUCENT)
        return;

    uint3 offsets = vertexIndices(record, triangle) * TERRAIN_VERTEX_WORDS;
    uint* words = bit_cast<uint*>(record.vertexBuffer);
    // The first corner is an upper one in the first triangle of a quad and a lower one in the second.
    float depth = (triangle & 1) == 0 ? barycentrics.x + barycentrics.y : 1 - barycentrics.x - barycentrics.y;
    if (!LightWord(words[offsets.x + LIGHT_WORD]).hasFringe || depth >= FRINGE_HEIGHT)
        return;

    surface.tint = loadTint(words + offsets.x);
    // In place of a color, the second corner has the way from the side's texture to that of the top.
    float2 toTop = unpackSnorm2x16ToFloat(words[offsets.y + TINT_WORD]);
    surface.uv += toTop;
    surface.mapping.uvMiddle += toTop;
}

// What MaterialClassifier takes the surface that was hit for.
public SurfaceMaterial loadMaterial(GeometryRecord record, uint triangle)
{
    if (all(record.materialBuffer == 0))
        return record.material;

    uint quad = triangle / 2;
    uint* pairs = bit_cast<uint*>(record.materialBuffer);
    return SurfaceMaterial(pairs[quad / 2] >> (quad % 2 * 16) & 0xFFFF);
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
    float3 previous = a + (b - a) * barycentrics.x + (c - a) * barycentrics.y;
    return record.hasFlag(FLAG_WAVING) ? previous + record.origin + cameraDelta : previous;
}
