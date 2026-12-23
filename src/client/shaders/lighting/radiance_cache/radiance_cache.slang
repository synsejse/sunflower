// The light that falls on the surfaces around the camera, remembered by place instead of by pixel. A path that ends on
// a surface finds there what earlier paths have found, and so all further bounces of the light.
//
// NVIDIA's SHaRC does the work: a hash table of cells, each for one side of the blocks in a small cube of the world.
// RadianceCache.java owns it. radiance_cache_update_pass.slang and translucent_light_pass.slang add to cacheSums, and
// radiance_cache_resolve_pass.slang turns those sums into cacheCells at the end of a frame, for the next one.
module radiance_cache;
import common.frame;
import common.noise;
import geometry.vertex_light_word;

#define SHARC_UPDATE 1
// Paths ask the cache themselves, before they look for light that it knows already.
#define SHARC_ENABLE_CACHE_RESAMPLING 0
// A surface also gets the light that a path finds on the next two.
#define SHARC_PROPAGATION_DEPTH 2
// Cells hold light before it meets the surface's color.
#define SHARC_MATERIAL_DEMODULATION 1
// A cell with no more samples than this counts as unknown. A few hits on the edge of a block would otherwise light its
// surroundings.
#define SHARC_SAMPLE_NUM_THRESHOLD 4
#define SHARC_ENABLE_RESPONSIVE_LIGHTING 0
// A cell that has only found less light than it holds for 32 frames starts over, so the light of a broken lamp doesn't
// linger for as long as cells average.
#define SHARC_ENABLE_FADE_ACCELERATION 1
#define SHARC_ENABLE_GLSL 0
#include <Sharc/SharcCommon.h>

// RadianceCache.CELLS
public static const uint CELL_COUNT = 1 << 20;

// Of the smallest cells, a quarter of a block wide. They reach up to 8 to 16 blocks, and double in size with the
// distance from there on. Powers of two, so that they line up with the blocks.
static const float SCENE_SCALE = 32;
static const float LEVEL_BIAS = -2;
// Cells grow no larger from here on, two blocks.
static const float LARGEST_CELL_DISTANCE = 127;
// Moves positions from the surface into the block behind it, whose cell then belongs to nothing on the other side.
static const float INTO_BLOCK = 0.01;

// The sums have 32 bits. With this much light, 16,000 paths a frame fit into a cell.
static const float MAX_LIGHT = 64;
static const float SUM_SCALE = 1 << 12;
static const float MIN_ALBEDO = 1e-3;
// More samples than this don't give a cell more weight among others.
static const float FULL_WEIGHT_SAMPLES = 64;

// SceneBindings binds these.
[[vk::binding(10, 0)]] RWStructuredBuffer<uint64_t> cacheKeys;
[[vk::binding(11, 0)]] RWStructuredBuffer<SharcAccumulationData> cacheSums;
[[vk::binding(12, 0)]] RWStructuredBuffer<SharcPackedData> cacheCells;

SharcParameters cacheSeenFrom(float3 cameraPosition)
{
    SharcParameters cache;
    cache.hashGridParameters = { cameraPosition, SHARC_GRID_LOGARITHM_BASE, SCENE_SCALE, LEVEL_BIAS };
    cache.hashGridData.capacity = CELL_COUNT;
    cache.hashGridData.hashEntriesBuffer = cacheKeys;
    cache.radianceScale = SUM_SCALE;
    cache.accumulationBuffer = cacheSums;
    cache.resolvedBuffer = cacheCells;
    return cache;
}

// The cache as it is to be asked about one place, relative to the camera. The camera's distance only decides how large
// cells are, so a random one makes it one of two sizes, and no edge shows where they meet.
SharcParameters cacheAround(float3 position, inout Random random)
{
    float distance = length(position);
    float seenDistance = min(distance * exp2(random.next()), LARGEST_CELL_DISTANCE);
    float3 toCamera = distance > 0 ? -position * (seenDistance / distance) : 0;
    return cacheSeenFrom(frame.cameraWorldPosition + position + toCamera);
}

float cellSize(SharcParameters cache, float3 worldPosition)
{
    return HashGridGetVoxelSize(HashGridGetLevel(worldPosition, cache.hashGridParameters), cache.hashGridParameters);
}

// The size of the cells around a place, in blocks.
public float cellSizeAt(float3 position, inout Random random)
{
    return cellSize(cacheAround(position, random), frame.cameraWorldPosition + position);
}

public struct CachedLight
{
    // Over pi, before it meets the surface's color.
    public float3 light;
    // How many samples it is the average of.
    public float samples;

    public property bool isKnown
    {
        get { return samples > SHARC_SAMPLE_NUM_THRESHOLD; }
    }

    public static CachedLight none()
    {
        return { 0, 0 };
    }
};

// What a cell holds the light of. Each takes light in ways of its own, even in the same place.
public enum CellContent : uint
{
    Solid,
    Foliage,
    // Of water, glass and the like, see translucent_light.slang. Only water has the sun in its light.
    Translucent,
};

// Where a surface looks for its light, and where paths leave it.
public struct CachePlace
{
    // Relative to the camera.
    float3 position;
    // Only the side of a block that it is closest to counts.
    float3 normal;
    CellContent content;

    public __init(float3 position, float3 normal, CellContent content)
    {
        this.position = position;
        this.normal = normal;
        this.content = content;
    }

    // Of anything but CellContent::Translucent. Crossed quads have no sides, and are lit as if they faced up.
    public __init(float3 position, float3 geometricNormal, Foliage foliage)
    {
        this.position = position;
        normal = foliage == Foliage::Plant ? float3(0, 1, 0) : geometricNormal;
        content = foliage != Foliage::None ? CellContent::Foliage : CellContent::Solid;
    }

    SharcHitData hitAt(float3 point)
    {
        // SHaRC only tells the eight corners apart that a normal can point to. That is one for each side of solid
        // blocks and one for each other content, which isn't in the same place as its own other sides.
        uint corner = content == CellContent::Solid ? facing(normal) : 5 + uint(content);
        SharcHitData hit;
        hit.positionWorld = frame.cameraWorldPosition + point - normal * INTO_BLOCK;
        hit.normalWorld = select(uint3(corner, corner >> 1, corner >> 2) & 1, -1.0, 1.0);
        hit.materialDemodulation = 1;
        return hit;
    }

    CachedLight lightAt(SharcParameters cache, float3 point)
    {
        // As SharcGetCachedRadiance does, which keeps the number of samples to itself.
        SharcHitData hit = hitAt(point);
        HashGridKey key;
        HashGridIndex cell = HashGridFindEntry(cache.hashGridData, hit.positionWorld, hit.normalWorld,
            cache.hashGridParameters, key);
        if (cell == HASH_GRID_INVALID_CACHE_INDEX)
            return CachedLight.none();

        SharcVoxelData held = SharcGetVoxelData(cacheCells, cell);
        return { held.accumulatedRadiance.radiance, held.accumulatedSampleNum };
    }

    // The light around here, from a random point of a square as large as a cell. Over a few pixels or frames that
    // blends the cells into each other. Where there is no light, as the surface may end, the place's own has to do.
    public CachedLight load(inout Random random)
    {
        SharcParameters cache = cacheAround(position, random);
        float2 offset = (random.next2() - 0.5) * cellSize(cache, hitAt(position).positionWorld);
        CachedLight nearby = lightAt(cache, position + mul(basisAround(normal), float3(offset, 0)));
        return nearby.isKnown ? nearby : lightAt(cache, position);
    }

    // The same without noise, for what no denoiser smooths: blended from the four closest cells along the surface.
    // Cells count by their samples, as one past the edge of the surface only gets a few stray ones, and its light
    // changes with each of them.
    public CachedLight loadBlended(inout Random random)
    {
        static const float3x3 AXES = { 1, 0, 0, 0, 1, 0, 0, 0, 1 };

        SharcParameters cache = cacheAround(position, random);
        float3 center = hitAt(position).positionWorld;
        float size = cellSize(cache, center);
        uint side = facing(normal) / 2;
        float3 across = AXES[side == 0 ? 1 : 0];
        float3 along = AXES[side == 2 ? 1 : 2];
        float2 first = frac(float2(dot(center, across), dot(center, along)) / size - 0.5);
        float4 sum = 0;
        float mostSamples = 0;
        for (uint i = 0; i < 4; i++)
        {
            float2 step = float2(i & 1, i >> 1);
            float2 offset = (step - first) * size;
            CachedLight cell = lightAt(cache, position + across * offset.x + along * offset.y);
            float2 weight = select(step == 1, first, 1 - first);
            if (!cell.isKnown)
                continue;

            sum += float4(cell.light, 1) * (weight.x * weight.y * min(cell.samples, FULL_WEIGHT_SAMPLES));
            mostSamples = max(mostSamples, cell.samples);
        }
        if (sum.a == 0)
            return CachedLight.none();
        return { sum.rgb / sum.a, mostSamples };
    }
};

// A path that leaves the light it finds in the cells of all surfaces along it.
public struct CachePath
{
    SharcState state;

    public __init()
    {
        state = {};
        SharcInit(state);
    }

    // Goes on from a surface that this much light falls on straight from its sources. False if there is no room for it.
    [mutating]
    public bool meet(CachePlace place, float3 light, float3 albedo, inout Random random)
    {
        SharcParameters cache = cacheAround(place.position, random);
        SharcHitData hit = place.hitAt(place.position);
        hit.materialDemodulation = max(albedo, MIN_ALBEDO);
        bool hasRoom = SharcUpdateHit(cache, state, hit, limited(light) * hit.materialDemodulation, 0);
        carry(hit.materialDemodulation);
        return hasRoom;
    }

    // What share of all light from farther on reaches the last surface.
    [mutating]
    public void carry(float3 share)
    {
        SharcSetThroughput(state, share);
    }

    // Light that comes from no surface, that a surface gives off itself, or that the cache knows of.
    public void add(float3 light)
    {
        SharcUpdateMiss(cacheSeenFrom(frame.cameraWorldPosition), state, limited(light));
    }
};

// For radiance_cache_resolve_pass.slang.
public void resolveCell(uint cell, uint historyFrames, uint evictionAge)
{
    SharcResolveParameters settings;
    settings.cameraPositionPrev = frame.cameraWorldPosition - frame.cameraDelta;
    settings.accumulationFrameNum = historyFrames;
    settings.responsiveFrameNum = 0;
    settings.staleFrameNumMax = evictionAge;
    settings.frameIndex = frame.frameIndex;

    // SHaRC notes a frame without a path as one with less light, so a cell that few paths reach would start over after
    // a few dark samples in a row. This keeps what it noted before.
    bool hasSamples = SharcGetAccumulatedSampleNum(cacheSums[cell]) > 0;
    uint darkerFrames = cacheCells[cell].sampleDataExt;
    SharcResolveEntry(cell, cacheSeenFrom(frame.cameraWorldPosition), settings);
    if (!hasSamples && cacheKeys[cell] != HASH_GRID_INVALID_HASH_KEY)
        cacheCells[cell].sampleDataExt = darkerFrames;
}

// Keeps its color where it is too bright.
float3 limited(float3 light)
{
    return max(light, 0) * min(1, MAX_LIGHT / max(max3(light.r, light.g, light.b), 1e-6));
}

// Which of the six directions a normal is closest to.
uint facing(float3 normal)
{
    float3 size = abs(normal);
    uint axis = size.x > max(size.y, size.z) ? 0 : size.y > size.z ? 1 : 2;
    return axis * 2 + (normal[axis] < 0 ? 1 : 0);
}
