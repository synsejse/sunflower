// The light that falls on the surfaces around the camera, remembered by place instead of by pixel. A path that ends on
// a surface finds there what earlier paths have found, and so all further bounces of the light.
//
// A spatial hash like NVIDIA's SHaRC: a table of cells, each for one side of the blocks in a small cube of the world.
// RadianceCache.java owns it. radiance_cache_update_pass.slang and translucent_light_pass.slang add to cacheSamples,
// and radiance_cache_resolve_pass.slang turns those sums into cacheEntries before the next frame.
module radiance_cache;
import common.frame;
import common.noise;
import geometry.vertex_light_word;

// Mirrored in RadianceCache. A key can only be in one bucket, so there is nothing to probe beyond it.
public static const uint BUCKET_SLOTS = 8;
static const uint BUCKET_BITS = 16;
public static const uint SLOT_COUNT = BUCKET_SLOTS << BUCKET_BITS;

// cacheEntries: the tag of each slot, 0 if it is free, then its CacheEntry.
public static const uint ENTRIES = SLOT_COUNT * 4;
public static const uint ENTRY_BYTES = 12;
// cacheSamples: the tags that new cells ask for, how many samples each slot got, then their sums.
public static const uint CLAIMS = 0;
public static const uint COUNTS = SLOT_COUNT * 4;
public static const uint SUMS = SLOT_COUNT * 8;
public static const uint SUM_BYTES = 12;

// Of one slot and frame. With this many of the brightest the sums still fit into 32 bits.
public static const uint MAX_FRAME_SAMPLES = 1024;
static const float MAX_LIGHT = 64;
public static const float SUM_SCALE = 1 << 15;

// In blocks. Cells are this small up to a distance, and from there on grow with it.
static const float SMALLEST_CELL = 0.25;
static const float SMALLEST_CELL_DISTANCE = 10;
static const uint LARGEST_LEVEL = 3;
// Moves positions from the surface into the block behind it, whose cell then belongs to nothing on the other side.
static const float INTO_BLOCK = 0.01;

static const uint3 QUARTER_BLOCK_MASK = uint3(0x1FFF, 0xFFF, 0x1FFF);
static const uint TAG_OCCUPIED = 1u << 31;
static const uint NO_SLOT = 0xFFFFFFFF;

// SceneBindings binds these. The first is read-only, so that all passes after the resolve can overlap.
[[vk::binding(10, 0)]] ByteAddressBuffer cacheEntries;
[[vk::binding(11, 0)]] RWByteAddressBuffer cacheSamples;

public struct CachedLight
{
    // Over pi, before it meets the surface's color.
    public float3 light;
    public uint samples;

    public static CachedLight none()
    {
        return { 0, 0 };
    }

    public bool isKnown()
    {
        return samples > 0;
    }
};

// What the table keeps of a cell, 12 bytes: its light as half floats, a sample count and the last frame with one.
public struct CacheEntry
{
    public float3 light;
    public uint samples;
    uint latestFrame;

    public __init(uint3 words)
    {
        light = float3(unpackHalf2x16ToFloat(words.x), f16tof32(words.y & 0xFFFF));
        samples = words.y >> 16;
        latestFrame = words.z;
    }

    public __init(float3 light, uint samples)
    {
        this.light = light;
        this.samples = samples;
        latestFrame = frame.frameIndex;
    }

    public uint3 packed()
    {
        return uint3(packHalf2x16(light.xy), f32tof16(light.z) | samples << 16, latestFrame);
    }

    public uint age()
    {
        return frame.frameIndex - latestFrame;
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

// Bucket and tag hold a cell's whole key between them, so different cells never get mixed up.
struct CacheCell
{
    uint firstSlot;
    uint tag;

    CachedLight load()
    {
        // No tag is there twice, so this adds up one index and zeros.
        uint4 found = select(cacheEntries.Load4(firstSlot * 4) == tag, uint4(1, 2, 3, 4), 0)
            | select(cacheEntries.Load4(firstSlot * 4 + 16) == tag, uint4(5, 6, 7, 8), 0);
        uint index = found.x | found.y | found.z | found.w;
        if (index == 0)
            return CachedLight.none();

        CacheEntry entry = CacheEntry(cacheEntries.Load3(ENTRIES + (firstSlot + index - 1) * ENTRY_BYTES));
        return { entry.light, entry.samples };
    }

    // The cell's place in the table, or one for it from the next frame on. Others that ask for the same cell at this
    // moment get the same one.
    uint findSlot()
    {
        uint slot = firstSlot;
        for (; slot < firstSlot + BUCKET_SLOTS; slot++)
        {
            if (cacheEntries.Load(slot * 4) == tag)
                return slot;
        }

        for (slot = firstSlot; slot < firstSlot + BUCKET_SLOTS; slot++)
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
};

// The size of the cells around a place, in blocks.
public float cellSizeAt(float3 position)
{
    return SMALLEST_CELL * clamp(length(position) / SMALLEST_CELL_DISTANCE, 1, 1 << LARGEST_LEVEL);
}

// Where a surface looks for its light, and where paths leave it. Cells double in size from level to level. Each access
// takes one of the two levels closest to cellSizeAt, so that no edge shows where they meet.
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

    uint randomLevel(inout Random random)
    {
        return min(uint(log2(cellSizeAt(position) / SMALLEST_CELL) + random.next()), LARGEST_LEVEL);
    }

    // In cells of the smallest level. The grid stays in place as the camera moves. With QUARTER_BLOCK_MASK it repeats
    // after 2048 blocks to the sides and 1024 up, by when cells have long been evicted.
    float3 inGrid(float3 point)
    {
        float3 fromCameraBlock = (point - normal * INTO_BLOCK - frame.cameraBlockOrigin) / SMALLEST_CELL;
        uint key = frame.cameraBlockKey;
        uint3 block = uint3(key & 0x7FF, key >> 22, key >> 11 & 0x7FF);
        uint3 cell = block * uint(1 / SMALLEST_CELL) + uint3(int3(floor(fromCameraBlock))) & QUARTER_BLOCK_MASK;
        return float3(cell) + frac(fromCameraBlock);
    }

    CacheCell cellAt(uint3 cell, uint level)
    {
        // The tag has 13 bits each for X and Z and 5 for Y. The bucket carries the other 7 bits of Y,
        // two for the level, three for the face and two for the kind of surface.
        uint low = cell.x | cell.z << 13 | (cell.y & 0x1F) << 26;
        uint high = cell.y >> 5 | level << 7 | facing(normal) << 9 | uint(content) << 12;
        uint bucket = scramble(low) >> (32 - BUCKET_BITS) ^ high;
        return { bucket * BUCKET_SLOTS, low | TAG_OCCUPIED };
    }

    CacheCell cellAt(float3 point, uint level)
    {
        return cellAt(uint3(inGrid(point)) >> level, level);
    }

    // The light around here, from a random point of a square as large as a cell. Over a few pixels or frames that
    // blends the cells into each other. Where there is no light, as the surface may end, the place's own has to do.
    public CachedLight load(inout Random random)
    {
        uint level = randomLevel(random);
        float2 offset = (random.next2() - 0.5) * SMALLEST_CELL * (1u << level);
        CachedLight nearby = cellAt(position + mul(basisAround(normal), float3(offset, 0)), level).load();
        return nearby.isKnown() ? nearby : cellAt(position, level).load();
    }

    // The same without noise, for what no denoiser smooths: blended from the four closest cells along the surface.
    public CachedLight loadBlended(inout Random random)
    {
        static const uint2 PLANE_AXES[3] = { uint2(1, 2), uint2(0, 2), uint2(0, 1) };

        uint level = randomLevel(random);
        uint2 axes = PLANE_AXES[facing(normal) / 2];
        float3 middle = inGrid(position) / (1u << level);
        float2 first = float2(middle[axes.x], middle[axes.y]) - 0.5;
        float4 sum = 0;
        for (uint i = 0; i < 4; i++)
        {
            int2 step = int2(i & 1, i >> 1);
            int3 cell = int3(middle);
            cell[axes.x] = int(floor(first.x)) + step.x;
            cell[axes.y] = int(floor(first.y)) + step.y;
            CachedLight light = cellAt(uint3(cell) & (QUARTER_BLOCK_MASK >> level), level).load();
            float2 weight = select(step == 1, frac(first), 1 - frac(first));
            if (light.isKnown())
                sum += float4(light.light, 1) * (weight.x * weight.y);
        }
        if (sum.a == 0)
            return CachedLight.none();
        return { sum.rgb / sum.a, 1 };
    }

    // Adds a sample of the light, over pi.
    public void add(float3 light, inout Random random)
    {
        uint slot = cellAt(position, randomLevel(random)).findSlot();
        if (slot == NO_SLOT)
            return;

        uint count;
        cacheSamples.InterlockedAdd(COUNTS + slot * 4, 1, count);
        if (count >= MAX_FRAME_SAMPLES)
            return;

        // Keeps its color where it is too bright.
        light *= min(1, MAX_LIGHT / max(max3(light.r, light.g, light.b), 1e-6));
        uint3 sum = uint3(max(light, 0) * SUM_SCALE + 0.5);
        uint unused;
        cacheSamples.InterlockedAdd(SUMS + slot * SUM_BYTES, sum.r, unused);
        cacheSamples.InterlockedAdd(SUMS + slot * SUM_BYTES + 4, sum.g, unused);
        cacheSamples.InterlockedAdd(SUMS + slot * SUM_BYTES + 8, sum.b, unused);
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
