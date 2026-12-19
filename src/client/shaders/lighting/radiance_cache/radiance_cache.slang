// All light that falls on the surfaces around the camera, remembered by place instead of by pixel. Rays that end on a
// surface find it lit already, by the sun, by emitters and by all bounces so far.
//
// A hash table of cells, each for one side of the blocks in a small cube of the world. RadianceCache.java owns it.
// radiance_cache_update_pass.slang and translucent_light_pass.slang find light for cacheSamples, and
// radiance_cache_resolve_pass.slang turns that into entries before the next frame. Everything else only reads
// cacheEntries.
module radiance_cache;
import common.color;
import common.frame;
import common.math;
import foliage.foliage;
import geometry.vertex_light_word;

// Mirrored in RadianceCache. A key can only be in one bucket, so there is nothing to probe beyond it.
public static const uint BUCKET_SLOTS = 8;
static const uint BUCKET_BITS = 16;
public static const uint SLOT_COUNT = BUCKET_SLOTS << BUCKET_BITS;

// cacheEntries: the tag of each slot, 0 if it is free, then its entry, then how much of its direct light is the sun's.
// Few need the last of these, so it lies apart.
public static const uint ENTRIES = SLOT_COUNT * 4;
public static const uint ENTRY_BYTES = 16;
public static const uint SUNLIGHT = ENTRIES + SLOT_COUNT * ENTRY_BYTES;
// cacheSamples: the tags that new cells ask for, how many samples each slot got, then their sums of direct light,
// indirect light, and the luminance of the sun's.
public static const uint CLAIMS = 0;
public static const uint COUNTS = SLOT_COUNT * 4;
public static const uint SUMS = SLOT_COUNT * 8;
public static const uint SUMS_BYTES = 28;

// Of one slot and frame. Further ones would only queue up for the same words. With this many of the brightest the sums
// still fit into 32 bits.
public static const uint MAX_FRAME_SAMPLES = 32;
static const float MAX_LIGHT = 64;
public static const float SUM_SCALE = 1 << 20;
// Fewer samples than this say too little about a cell.
public static const uint WARM_SAMPLES = 16;

// Where cells double their size, from half a block on.
static const float2 LEVEL_DISTANCES = float2(32, 96);
static const float SMALLEST_CELL = 0.5;
// A place gets the cells of another level as the camera moves, and those would start cold. This close to where two
// levels meet, translucent_light_pass.slang fills both.
static const float LEVEL_OVERLAP = 8;
// Moves positions from the surface into the block behind it, whose cell then belongs to nothing on the other side.
static const float INTO_BLOCK = 0.01;

static const uint3 HALF_BLOCK_MASK = uint3(0xFFF, 0x7FF, 0xFFF);

static const uint TAG_OCCUPIED = 1u << 31;
// Where CellContent lies in the part of a key that only the bucket holds.
static const uint CONTENT_SHIFT = 9;
static const uint NO_SLOT = 0xFFFFFFFF;

// SceneBindings binds these. The first is read-only, so that all passes after the resolve can overlap.
[[vk::binding(10, 0)]] ByteAddressBuffer cacheEntries;
[[vk::binding(11, 0)]] RWByteAddressBuffer cacheSamples;

// Light over pi before it meets the surface's color, as everywhere.
public struct CachedLight
{
    // From the sun and from emitters.
    public float3 direct;
    // By way of other surfaces and from the sky.
    public float3 indirect;
    public uint samples;
    // Where it is, NO_SLOT if there is no such cell yet.
    public uint slot;
    // Whether what it holds is from before it lost its light, see CacheEntry.
    public bool startsOver;

    public static CachedLight none()
    {
        return { 0, 0, 0, NO_SLOT, false };
    }

    // Whether it holds any light at all that is still true. A single sample says little, which is enough for those who
    // average many cells, as the rays for diffuse light do.
    public bool hasLight()
    {
        return samples > 0 && !startsOver;
    }

    public bool isWarm()
    {
        return samples >= WARM_SAMPLES;
    }

    public float3 total()
    {
        return direct + indirect;
    }

    // The same without the sun's.
    public float3 besideSun()
    {
        if (slot == NO_SLOT)
            return 0;

        float sunlight = asfloat(cacheEntries.Load(SUNLIGHT + slot * 4));
        return direct * saturate(1 - sunlight / max(luminance(direct), 1e-6)) + indirect;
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

// Which of the six directions a normal is closest to.
uint facing(float3 normal)
{
    float3 size = abs(normal);
    uint axis = size.x > max(size.y, size.z) ? 0 : size.y > size.z ? 1 : 2;
    return axis * 2 + (normal[axis] < 0 ? 1 : 0);
}

uint scramble(uint value)
{
    value = (value ^ value >> 16) * 0x7FEB352D;
    value = (value ^ value >> 15) * 0x846CA68B;
    return value ^ value >> 16;
}

public uint levelAt(float3 position)
{
    float distance = length(position);
    return distance < LEVEL_DISTANCES.x ? 0 : distance < LEVEL_DISTANCES.y ? 1 : 2;
}

// The level beyond the nearest place where two levels meet, or the position's own if that is further than
// LEVEL_OVERLAP.
public uint levelAcross(float3 position)
{
    float distance = length(position);
    for (uint level = 0; level < 2; level++)
    {
        if (abs(distance - LEVEL_DISTANCES[level]) < LEVEL_OVERLAP)
            return distance < LEVEL_DISTANCES[level] ? level + 1 : level;
    }
    return levelAt(position);
}

// Where a surface lies on the grid of the smallest cells, the same for a place wherever the camera is. With
// HALF_BLOCK_MASK it repeats after 2048 blocks to the sides and 1024 up, by when cells have long been evicted.
// `inCell` is how far into the cell that is, from 0 to 1.
uint3 halfBlocksAt(float3 position, float3 normal, out float3 inCell)
{
    float3 fromCameraBlock = (position - normal * INTO_BLOCK - frame.cameraBlockOrigin) / SMALLEST_CELL;
    float3 halfBlocks = floor(fromCameraBlock);
    inCell = fromCameraBlock - halfBlocks;
    uint key = frame.cameraBlockKey;
    return uint3(key & 0x7FF, key >> 22, key >> 11 & 0x7FF) * 2 + uint3(int3(halfBlocks));
}

uint3 halfBlocksAt(float3 position, float3 normal)
{
    float3 inCell;
    return halfBlocksAt(position, normal, inCell);
}

// The cell that a surface is in. Bucket and tag hold its whole key between them, so different cells never get mixed up.
public struct CacheCell
{
    public uint bucket;
    public uint tag;
    // In blocks.
    public float size;

    // `position` is relative to the camera.
    public __init(float3 position, float3 geometricNormal, Foliage foliage)
    {
        // Crossed quads have no sides, and are lit as if they faced up.
        float3 normal = isPlant(foliage) ? float3(0, 1, 0) : geometricNormal;
        CellContent content = foliage != Foliage::None ? CellContent::Foliage : CellContent::Solid;
        this = CacheCell(halfBlocksAt(position, normal), levelAt(position), normal, content);
    }

    // For CellContent::Translucent, on levelAt or levelAcross.
    public __init(float3 position, float3 normal, uint level)
    {
        this = CacheCell(halfBlocksAt(position, normal), level, normal, CellContent::Translucent);
    }

    __init(uint3 halfBlocks, uint level, float3 normal, CellContent content)
    {
        size = SMALLEST_CELL * (1u << level);
        uint3 cell = (halfBlocks & HALF_BLOCK_MASK) >> level;
        uint low = cell.x | cell.z << 12 | (cell.y & 0x7F) << 24;
        uint high = cell.y >> 7 | level << 4 | facing(normal) << 6 | uint(content) << CONTENT_SHIFT;
        tag = low | TAG_OCCUPIED;
        bucket = scramble(low) >> (32 - BUCKET_BITS) ^ high;
    }

    uint firstSlot()
    {
        return bucket * BUCKET_SLOTS;
    }

    public CachedLight load()
    {
        uint address = firstSlot() * 4;
        // No tag is there twice, so this adds up one index and zeros.
        uint4 found = select(cacheEntries.Load4(address) == tag, uint4(1, 2, 3, 4), 0)
            | select(cacheEntries.Load4(address + 16) == tag, uint4(5, 6, 7, 8), 0);
        uint index = found.x | found.y | found.z | found.w;
        if (index == 0)
            return CachedLight.none();

        uint slot = firstSlot() + index - 1;
        CacheEntry entry = CacheEntry(cacheEntries.Load4(ENTRIES + slot * ENTRY_BYTES));
        return { entry.direct, entry.indirect, entry.samples, slot, entry.startsOver };
    }

    // Finds a place for a cell that isn't in cacheEntries. Others that do the same at this moment find the same one.
    uint claimSlot()
    {
        for (uint slot = firstSlot(); slot < firstSlot() + BUCKET_SLOTS; slot++)
        {
            if (cacheEntries.Load(slot * 4) != 0)
                continue;

            uint claimed;
            cacheSamples.InterlockedCompareExchange(CLAIMS + slot * 4, 0, tag, claimed);
            if (claimed == 0 || claimed == tag)
                return slot;
        }
        return NO_SLOT;
    }

    // Adds light that was just found here, which must not be the cell's own. `cached` is what load() returned, and
    // `sunlight` the luminance of the sun's part of `direct`.
    public void add(CachedLight cached, float3 direct, float sunlight, float3 indirect)
    {
        uint slot = cached.slot != NO_SLOT ? cached.slot : claimSlot();
        if (slot == NO_SLOT)
            return;

        uint count = cacheSamples.Load(COUNTS + slot * 4);
        if (count < MAX_FRAME_SAMPLES)
            cacheSamples.InterlockedAdd(COUNTS + slot * 4, 1, count);
        if (count >= MAX_FRAME_SAMPLES)
            return;

        addToSum(SUMS + slot * SUMS_BYTES, direct);
        addToSum(SUMS + slot * SUMS_BYTES + 12, indirect);
        if (sunlight > 0)
            cacheSamples.InterlockedAdd(
                SUMS + slot * SUMS_BYTES + 24, uint(min(sunlight, MAX_LIGHT) * SUM_SCALE + 0.5));
    }

    // How many pixels it covers, for a surface this far away that faces the camera.
    public float pixels(float distance)
    {
        return pow2(size / (distance * frame.pixelSpread));
    }
};

// What the cell in a slot holds. Its bucket and its tag tell that between them, as CacheCell has made them.
public CellContent contentOf(uint slot, uint tag)
{
    uint high = slot / BUCKET_SLOTS ^ scramble(tag & ~TAG_OCCUPIED) >> (32 - BUCKET_BITS);
    return (CellContent)(high >> CONTENT_SHIFT);
}

void addToSum(uint address, float3 light)
{
    // Keeps its color where it is too bright.
    light = max(light, 0);
    light *= min(1, MAX_LIGHT / max(max3(light.r, light.g, light.b), 1e-6));
    uint3 sum = uint3(light * SUM_SCALE + 0.5);
    cacheSamples.InterlockedAdd(address, sum.x);
    cacheSamples.InterlockedAdd(address + 4, sum.y);
    cacheSamples.InterlockedAdd(address + 8, sum.z);
}

// The light of the ground below a place, for what moves and so has no cell of its own: about the same arrives a little
// above the ground. Not warm if there is none that close, or none that the cache knows.
public CachedLight groundLightBelow(float3 position)
{
    static const float3 UP = float3(0, 1, 0);
    // In blocks, a little more than the tallest mobs.
    static const float REACH = 3;

    float cellSize = CacheCell(position, UP, Foliage::None).size;
    for (float depth = 0; depth <= REACH; depth += cellSize)
    {
        CachedLight ground = CacheCell(position - UP * depth, UP, Foliage::None).load();
        if (ground.isWarm())
            return ground;
    }
    return CachedLight.none();
}

// Light around a place, without the edges between cells.
public struct SmoothLight
{
    // Of everything but the sun.
    public float3 light;
    public float3 sun;
    // How much of it the cache knows, from 0 to 1.
    public float share;
};

// Blends the four cells of a surface that are closest to a point of it.
public SmoothLight smoothLight(float3 position, float3 normal, CellContent content)
{
    uint level = levelAt(position);
    float3 inCell;
    uint3 halfBlocks = halfBlocksAt(position, normal, inCell);
    uint cellSize = 1u << level;
    inCell = (float3(halfBlocks & (cellSize - 1)) + inCell) / cellSize;

    uint axis = facing(normal) / 2;
    uint2 sides = uint2((axis + 1) % 3, (axis + 2) % 3);
    float2 fromMiddle = float2(inCell[sides.x], inCell[sides.y]) - 0.5;
    SmoothLight result = { 0, 0, 0 };
    float weightSum = 0;
    for (uint i = 0; i < 4; i++)
    {
        bool2 isBeside = bool2((i & 1) != 0, (i & 2) != 0);
        float2 weights = select(isBeside, abs(fromMiddle), 1 - abs(fromMiddle));
        int2 steps = select(isBeside, select(fromMiddle < 0, int2(-1), int2(1)), int2(0)) * int(cellSize);
        uint3 place = halfBlocks;
        place[sides.x] += steps.x;
        place[sides.y] += steps.y;

        CachedLight cached = CacheCell(place, level, normal, content).load();
        float weight = weights.x * weights.y * min(float(cached.samples) / WARM_SAMPLES, 1);
        float3 besideSun = cached.besideSun();
        result.light += besideSun * weight;
        result.sun += (cached.total() - besideSun) * weight;
        weightSum += weight;
        // Those beside it may not exist, where the surface ends.
        if (i == 0)
            result.share = min(float(cached.samples) / WARM_SAMPLES, 1);
    }

    // On water, a cell that isn't warm would show as a square of its own. What it doesn't know, the four beside it
    // fill in.
    if (content == CellContent::Translucent && result.share < 1)
    {
        SmoothLight around = { 0, 0, 0 };
        float warmth = 0;
        for (uint i = 0; i < 4; i++)
        {
            uint3 place = halfBlocks;
            place[i < 2 ? sides.x : sides.y] += (i % 2 == 0 ? 1 : -1) * int(cellSize);

            CachedLight cached = CacheCell(place, level, normal, content).load();
            float weight = min(float(cached.samples) / WARM_SAMPLES, 1);
            float3 besideSun = cached.besideSun();
            around.light += besideSun * weight;
            around.sun += (cached.total() - besideSun) * weight;
            around.share = max(around.share, weight);
            warmth += weight;
        }

        float missing = (1 - min(weightSum, 1)) * around.share;
        result.light += around.light * missing / max(warmth, 1e-6);
        result.sun += around.sun * missing / max(warmth, 1e-6);
        result.share = max(result.share, around.share);
        weightSum += missing;
    }

    result.light /= max(weightSum, 1e-6);
    result.sun /= max(weightSum, 1e-6);
    return result;
}

// What the table keeps of a cell, 16 bytes: both lights as half floats, how many samples they are worth in 9 bits, the
// frame of the latest one in 7, and recentShare and scatter in 8 each.
public struct CacheEntry
{
    static const uint SAMPLES_BITS = 9;
    static const uint SAMPLES_MASK = (1u << SAMPLES_BITS) - 1;
    // The numbers above it are those below WARM_SAMPLES of a cell that starts over.
    static const uint MAX_SAMPLES = SAMPLES_MASK - WARM_SAMPLES;
    static const uint FRAME_MASK = 0x7F;
    static const float MAX_RECENT_SHARE = 4;
    // Stored as a logarithm.
    static const float2 SCATTER_OCTAVES = float2(-4, 8);

    public float3 direct;
    public float3 indirect;
    public uint samples;
    // Whether it has lost its light and counts frames in `samples` until it is warm again, see
    // radiance_cache_resolve_pass.slang.
    public bool startsOver;
    // The luminance of `direct` over the last few frames only, as a share of that of `direct`.
    public float recentShare;
    // How far single samples of direct light are from each other: their variance over the square of the average.
    public float scatter;
    uint latestFrame;

    public __init(uint4 words)
    {
        float2 middle = unpackHalf2x16ToFloat(words.y);
        direct = float3(unpackHalf2x16ToFloat(words.x), middle.x);
        indirect = float3(middle.y, unpackHalf2x16ToFloat(words.z));
        uint counted = words.w & SAMPLES_MASK;
        startsOver = counted > MAX_SAMPLES;
        samples = startsOver ? counted - MAX_SAMPLES - 1 : counted;
        latestFrame = words.w >> SAMPLES_BITS & FRAME_MASK;
        float2 packedStatistics = unpackUnorm4x8ToFloat(words.w).zw;
        recentShare = pow2(packedStatistics.x) * MAX_RECENT_SHARE;
        scatter = exp2(lerp(SCATTER_OCTAVES.x, SCATTER_OCTAVES.y, packedStatistics.y));
    }

    // As of this frame.
    public __init(float3 direct, float3 indirect, float recentShare, float scatter, uint samples, bool startsOver)
    {
        this.direct = direct;
        this.indirect = indirect;
        this.recentShare = recentShare;
        this.scatter = scatter;
        this.samples = min(samples, MAX_SAMPLES);
        this.startsOver = startsOver && samples < WARM_SAMPLES;
        this.latestFrame = frame.frameIndex & FRAME_MASK;
    }

    // Rounds up or down by `random`, as a single sample moves averages by less than a step.
    public uint4 packed(float2 random)
    {
        float2 statistics = float2(sqrt(recentShare / MAX_RECENT_SHARE),
            (log2(max(scatter, 1e-6)) - SCATTER_OCTAVES.x) / (SCATTER_OCTAVES.y - SCATTER_OCTAVES.x));
        uint2 steps = uint2(saturate(statistics) * 255 + random);
        uint counted = startsOver ? MAX_SAMPLES + 1 + samples : samples;
        return uint4(packHalf2x16(direct.xy), packHalf2x16(float2(direct.z, indirect.x)), packHalf2x16(indirect.yz),
            counted | latestFrame << SAMPLES_BITS | min(steps.x, 255) << 16 | min(steps.y, 255) << 24);
    }

    // How many frames ago something was added. Has to be checked more often than every 128 frames.
    public uint age()
    {
        return frame.frameIndex - latestFrame & FRAME_MASK;
    }
};
