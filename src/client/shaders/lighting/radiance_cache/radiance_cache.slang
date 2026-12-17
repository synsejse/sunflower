// All light that falls on the surfaces around the camera, remembered by place instead of by pixel. Rays that end on a
// surface find it lit already, by the sun, by emitters and by all bounces so far.
//
// A hash table of cells, each for one side of the blocks in a small cube of the world. RadianceCache.java owns it.
// radiance_cache_update_pass.slang finds light for cacheSamples, and radiance_cache_resolve_pass.slang turns that into
// entries before the next frame. Everything else only reads cacheEntries.
module radiance_cache;
import common.frame;
import common.math;
import foliage.foliage;
import geometry.vertex_light_word;

// Mirrored in RadianceCache. A key can only be in one bucket, so there is nothing to probe beyond it.
public static const uint BUCKET_SLOTS = 8;
static const uint BUCKET_BITS = 16;
public static const uint SLOT_COUNT = BUCKET_SLOTS << BUCKET_BITS;

// cacheEntries: the tag of each slot, 0 if it is free, then its entry.
public static const uint ENTRIES = SLOT_COUNT * 4;
public static const uint ENTRY_BYTES = 16;
// cacheSamples: the tags that new cells ask for, how many samples each slot got, then their sums.
public static const uint CLAIMS = 0;
public static const uint COUNTS = SLOT_COUNT * 4;
public static const uint SUMS = SLOT_COUNT * 8;
public static const uint SUMS_BYTES = 24;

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
// Moves positions from the surface into the block behind it, whose cell then belongs to nothing on the other side.
static const float INTO_BLOCK = 0.01;

static const uint TAG_OCCUPIED = 1u << 31;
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

    public static CachedLight none()
    {
        return { 0, 0, 0, NO_SLOT };
    }

    public bool isWarm()
    {
        return samples >= WARM_SAMPLES;
    }

    public float3 total()
    {
        return direct + indirect;
    }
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
        float distance = length(position);
        uint level = distance < LEVEL_DISTANCES.x ? 0 : distance < LEVEL_DISTANCES.y ? 1 : 2;
        size = SMALLEST_CELL * (1u << level);

        // Crossed quads have no sides, and are lit as if they faced up.
        float3 normal = isPlant(foliage) ? float3(0, 1, 0) : geometricNormal;
        float3 fromCameraBlock = position - normal * INTO_BLOCK - frame.cameraBlockOrigin;
        int3 halfBlocks = int3(floor(fromCameraBlock / SMALLEST_CELL));
        // The same for a place wherever the camera is. It repeats after 2048 blocks to the sides and 1024 up, by when
        // cells have long been evicted.
        uint key = frame.cameraBlockKey;
        uint x = ((key & 0x7FF) * 2 + halfBlocks.x & 0xFFF) >> level;
        uint z = ((key >> 11 & 0x7FF) * 2 + halfBlocks.z & 0xFFF) >> level;
        uint y = ((key >> 22) * 2 + halfBlocks.y & 0x7FF) >> level;

        uint low = x | z << 12 | (y & 0x7F) << 24;
        // Foliage takes light in ways of its own.
        uint high = y >> 7 | level << 4 | facing(normal) << 6 | (foliage != Foliage::None ? 1 << 9 : 0);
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
        return { entry.direct, entry.indirect, entry.samples, slot };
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

    // Adds light that was just found here, which must not be the cell's own. `cached` is what load() returned.
    public void add(CachedLight cached, float3 direct, float3 indirect)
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
    }

    // How many pixels it covers, for a surface this far away that faces the camera.
    public float pixels(float distance)
    {
        return pow2(size / (distance * frame.pixelSpread));
    }
};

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

// What the table keeps of a cell, 16 bytes: both lights as half floats, how many samples they are worth in 9 bits, the
// frame of the latest one in 7, and recentShare and scatter in 8 each.
public struct CacheEntry
{
    static const uint SAMPLES_BITS = 9;
    public static const uint MAX_SAMPLES = (1u << SAMPLES_BITS) - 1;
    static const uint FRAME_MASK = 0x7F;
    static const float MAX_RECENT_SHARE = 4;
    // Stored as a logarithm.
    static const float2 SCATTER_OCTAVES = float2(-4, 8);

    public float3 direct;
    public float3 indirect;
    public uint samples;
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
        samples = words.w & MAX_SAMPLES;
        latestFrame = words.w >> SAMPLES_BITS & FRAME_MASK;
        float2 packedStatistics = unpackUnorm4x8ToFloat(words.w).zw;
        recentShare = pow2(packedStatistics.x) * MAX_RECENT_SHARE;
        scatter = exp2(lerp(SCATTER_OCTAVES.x, SCATTER_OCTAVES.y, packedStatistics.y));
    }

    // As of this frame.
    public __init(float3 direct, float3 indirect, float recentShare, float scatter, uint samples)
    {
        this.direct = direct;
        this.indirect = indirect;
        this.recentShare = recentShare;
        this.scatter = scatter;
        this.samples = samples;
        this.latestFrame = frame.frameIndex & FRAME_MASK;
    }

    // Rounds up or down by `random`, as a single sample moves averages by less than a step.
    public uint4 packed(float2 random)
    {
        float2 statistics = float2(sqrt(recentShare / MAX_RECENT_SHARE),
            (log2(max(scatter, 1e-6)) - SCATTER_OCTAVES.x) / (SCATTER_OCTAVES.y - SCATTER_OCTAVES.x));
        uint2 steps = uint2(saturate(statistics) * 255 + random);
        return uint4(packHalf2x16(direct.xy), packHalf2x16(float2(direct.z, indirect.x)), packHalf2x16(indirect.yz),
            samples | latestFrame << SAMPLES_BITS | min(steps.x, 255) << 16 | min(steps.y, 255) << 24);
    }

    // How many frames ago something was added. Has to be checked more often than every 128 frames.
    public uint age()
    {
        return frame.frameIndex - latestFrame & FRAME_MASK;
    }
};
