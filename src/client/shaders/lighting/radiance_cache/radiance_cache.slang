// All light that falls on the surfaces around the camera, remembered by place instead of by pixel. Rays that end on a
// surface find it lit already, by the sun, by emitters and by all bounces so far.
//
// A hash table of cells, each for one side of the blocks in a small cube of the world. RadianceCache.java owns it.
// radiance_cache_update_pass.slang, translucent_light_pass.slang and hand_light_pass.slang add to cacheSamples.
// radiance_cache_resolve_pass.slang turns those sums into cacheEntries before the next frame.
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
// The share to aim for from camera rays. Other paths that hit this cell can still contribute.
static const float VISIBLE_SAMPLES = 16;
static const float MAX_LIGHT = 64;
public static const float SUM_SCALE = 1 << 20;
// Fewer samples than this say too little about a cell.
public static const uint WARM_SAMPLES = 16;

// Quarter-block cells are useful where a face can collect a warm sample count in two frames.
// Bound their reach so they cannot crowd the more distant levels out of the table.
static const float SMALLEST_CELL = 0.25;
static const float MAX_DETAIL_DISTANCE = 16;
static const float2 OUTER_DISTANCES = float2(32, 96);
// A place gets the cells of another level as the camera moves, and those would start cold. This close to where two
// levels meet, camera hits fill both.
static const float3 LEVEL_OVERLAP = float3(4, 8, 8);
// An old level can outlive a change of light. Borrow for at most one history window after its last update.
public static const uint HISTORY_FRAMES = 12;
// Moves positions from the surface into the block behind it, whose cell then belongs to nothing on the other side.
static const float INTO_BLOCK = 0.01;

static const uint3 QUARTER_BLOCK_MASK = uint3(0x1FFF, 0xFFF, 0x1FFF);

static const uint TAG_OCCUPIED = 1u << 31;
// Where CellContent lies in the part of a key that only the bucket holds.
static const uint CONTENT_SHIFT = 12;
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

    // From 0 to 1, where it is warm.
    float warmth()
    {
        return min(float(samples) / WARM_SAMPLES, 1);
    }

    public float3 total()
    {
        return direct + indirect;
    }

    // Across a short gap the point in the shadow can be in the same cell as a point in the light.
    public float3 atHit(float3 directAtHit, float distance, float cellSize)
    {
        return lerp(directAtHit, direct, smoothstep(0, cellSize, distance)) + indirect;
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

// A cache path covers a square of traced pixels.
float3 levelDistances()
{
    float pathSpread = frame.pixelSpread * frame.cachePathSpacing;
    float detail = SMALLEST_CELL / (sqrt(WARM_SAMPLES * 0.5) * pathSpread);
    return float3(min(detail, MAX_DETAIL_DISTANCE), OUTER_DISTANCES);
}

uint levelAt(float3 position)
{
    float distance = length(position);
    float3 levels = levelDistances();
    return distance < levels.x ? 0 : distance < levels.y ? 1 : distance < levels.z ? 2 : 3;
}

// The level across the nearest boundary, where the two levels overlap.
uint levelAcross(float3 position, uint levelHere)
{
    float distance = length(position);
    float3 levels = levelDistances();
    for (uint level = 0; level < 3; level++)
    {
        if (abs(distance - levels[level]) < LEVEL_OVERLAP[level])
            return distance < levels[level] ? level + 1 : level;
    }
    return levelHere;
}

// Where a surface lies on the grid of the smallest cells, the same for a place wherever the camera is. With
// QUARTER_BLOCK_MASK it repeats after 2048 blocks to the sides and 1024 up, by when cells have long been evicted.
// `inCell` is how far into the cell that is, from 0 to 1.
uint3 quarterBlocksAt(float3 position, float3 normal, out float3 inCell)
{
    float3 fromCameraBlock = (position - normal * INTO_BLOCK - frame.cameraBlockOrigin) / SMALLEST_CELL;
    float3 quarterBlocks = floor(fromCameraBlock);
    inCell = fromCameraBlock - quarterBlocks;
    uint key = frame.cameraBlockKey;
    uint3 block = uint3(key & 0x7FF, key >> 22, key >> 11 & 0x7FF);
    return block * uint(1 / SMALLEST_CELL) + uint3(int3(quarterBlocks));
}

// Where a surface looks for its light: at every level, one of the cells there.
public struct CachePlace
{
    // Relative to the camera.
    public float3 position;
    // Only the side of a block that it is closest to counts.
    public float3 normal;
    public CellContent content;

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

    CacheCell cellOf(uint level)
    {
        float3 inCell;
        return CacheCell(quarterBlocksAt(position, normal, inCell), level, normal, content);
    }

    public CacheCell cell()
    {
        return cellOf(levelAt(position));
    }

    void addTo(uint level, float3 direct, float sunlight, float3 indirect)
    {
        CacheCell cell = cellOf(level);
        uint slot;
        if (cell.reserve(cell.load(), slot))
            cell.add(slot, direct, sunlight, indirect);
    }

    // Adds a sample to its cell, and to the one that takes over here once the camera has come closer or moved away,
    // which must not be cold by then. For the rest see CacheCell.add.
    public void add(float3 direct, float sunlight, float3 indirect)
    {
        uint level = levelAt(position);
        addTo(level, direct, sunlight, indirect);
        uint across = levelAcross(position, level);
        if (across != level)
            addTo(across, direct, sunlight, indirect);
    }
};

// The cell that a surface is in. Bucket and tag hold its whole key between them, so different cells never get mixed up.
public struct CacheCell
{
    public uint bucket;
    public uint tag;
    // In blocks.
    public float size;

    __init(uint3 quarterBlocks, uint level, float3 normal, CellContent content)
    {
        size = SMALLEST_CELL * (1u << level);
        uint3 cell = (quarterBlocks & QUARTER_BLOCK_MASK) >> level;
        // The tag has 13 bits each for X and Z and 5 for Y. The bucket carries the other 7 bits of Y,
        // two for the level, three for the face and two for the kind of surface.
        uint low = cell.x | cell.z << 13 | (cell.y & 0x1F) << 26;
        uint high = cell.y >> 5 | level << 7 | facing(normal) << 9 | uint(content) << CONTENT_SHIFT;
        tag = low | TAG_OCCUPIED;
        bucket = scramble(low) >> (32 - BUCKET_BITS) ^ high;
    }

    uint firstSlot()
    {
        return bucket * BUCKET_SLOTS;
    }

    public CachedLight load(uint maxAge = ~0u)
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
        if (entry.age() > maxAge)
            return CachedLight.none();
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

    // Reserve before tracing. A separate non-atomic load would race the other paths updating this counter.
    public bool reserve(CachedLight cached, out uint slot)
    {
        slot = cached.slot != NO_SLOT ? cached.slot : claimSlot();
        if (slot == NO_SLOT)
            return false;

        uint count;
        cacheSamples.InterlockedAdd(COUNTS + slot * 4, 1, count);
        return count < MAX_FRAME_SAMPLES;
    }

    // Adds one reserved sample. `sunlight` is the luminance of the sun's part of `direct`.
    public void add(uint slot, float3 direct, float sunlight, float3 indirect)
    {
        addToSum(SUMS + slot * SUMS_BYTES, direct);
        addToSum(SUMS + slot * SUMS_BYTES + 12, indirect);
        uint sun = uint(clamp(sunlight, 0, MAX_LIGHT) * SUM_SCALE + 0.5);
        if (sun != 0)
            cacheSamples.InterlockedAdd(SUMS + slot * SUMS_BYTES + 24, sun);
    }

    // One pixel of each block of traced pixels gets a path, and one layer of it gets the sample. Up close that
    // would be far too many paths. Project the cell's area on the image plane to find how many to keep.
    public bool takesSample(float3 position, float3 normal, float noise, uint layers = 1)
    {
        float3 offset = position - frame.eye;
        float depth = dot(offset, frame.cameraForward);
        if (depth <= 0)
            return true;

        // The angle to the face foreshortens it, and towards the edge of the picture each pixel covers less solid
        // angle.
        float pixels = pow2(size / (depth * frame.pixelSpread)) * abs(dot(normal, offset)) / depth;
        return noise * pixels < VISIBLE_SAMPLES * frame.cachePathSpacing * frame.cachePathSpacing * layers;
    }
};

void addToSum(uint address, float3 light)
{
    // Keeps its color where it is too bright.
    light = max(light, 0);
    light *= min(1, MAX_LIGHT / max(max3(light.r, light.g, light.b), 1e-6));
    uint3 sum = uint3(light * SUM_SCALE + 0.5);
    if (sum.x != 0)
        cacheSamples.InterlockedAdd(address, sum.x);
    if (sum.y != 0)
        cacheSamples.InterlockedAdd(address + 4, sum.y);
    if (sum.z != 0)
        cacheSamples.InterlockedAdd(address + 8, sum.z);
}

// Only for shading. A writer must reserve the slot of its own level, even when the other one knows the light.
public CachedLight lightForHit(CachePlace place)
{
    uint level = levelAt(place.position);
    CachedLight here = place.cellOf(level).load();
    if (here.isWarm())
        return here;

    uint across = levelAcross(place.position, level);
    if (level == across)
        return here;

    CachedLight there = place.cellOf(across).load(HISTORY_FRAMES);
    if (!there.isWarm())
        return here;

    // As the cell fills, replace the borrowed light with its own. Never carry the other level's slot into a write.
    float3 direct = lerp(there.direct, here.direct, here.warmth());
    float3 indirect = lerp(there.indirect, here.indirect, here.warmth());
    return { direct, indirect, WARM_SAMPLES, NO_SLOT };
}

// The light of the ground below a place, for what moves and so has no cell of its own: about the same arrives a little
// above the ground. Not warm if there is none that close, or none that the cache knows.
public CachedLight groundLightBelow(float3 position)
{
    // In blocks, a little more than the tallest mobs.
    static const float REACH = 3;

    CachePlace place = CachePlace(position, float3(0, 1, 0), CellContent::Solid);
    float cellSize = place.cell().size;
    for (float depth = 0; depth <= REACH; depth += cellSize)
    {
        place.position.y = position.y - depth;
        CachedLight ground = place.cell().load();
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

// The light of several cells, each multiplied by its weight.
struct LightSum
{
    float3 light;
    float3 sun;
    float weight;

    [mutating]
    void add(CachedLight cached, float cellWeight)
    {
        float3 besideSun = cached.besideSun();
        light += besideSun * cellWeight;
        sun += (cached.total() - besideSun) * cellWeight;
        weight += cellWeight;
    }
};

// Blends the four cells of a surface that are closest to a point of it.
SmoothLight smoothLightAt(CachePlace place, uint level, uint maxAge)
{
    float3 inCell;
    uint3 quarterBlocks = quarterBlocksAt(place.position, place.normal, inCell);
    uint cellSize = 1u << level;
    inCell = (float3(quarterBlocks & (cellSize - 1)) + inCell) / cellSize;

    uint axis = facing(place.normal) / 2;
    uint2 sides = uint2((axis + 1) % 3, (axis + 2) % 3);
    float2 fromMiddle = float2(inCell[sides.x], inCell[sides.y]) - 0.5;
    LightSum sum = { 0, 0, 0 };
    float share = 0;
    for (uint i = 0; i < 4; i++)
    {
        bool2 isBeside = bool2((i & 1) != 0, (i & 2) != 0);
        float2 weights = select(isBeside, abs(fromMiddle), 1 - abs(fromMiddle));
        int2 steps = select(isBeside, select(fromMiddle < 0, int2(-1), int2(1)), int2(0)) * int(cellSize);
        uint3 beside = quarterBlocks;
        beside[sides.x] += steps.x;
        beside[sides.y] += steps.y;

        CachedLight cached = CacheCell(beside, level, place.normal, place.content).load(maxAge);
        sum.add(cached, weights.x * weights.y * cached.warmth());
        // Those beside it may not exist, where the surface ends.
        if (i == 0)
            share = cached.warmth();
    }

    // On water, a cell that isn't warm would show as a square of its own. What it doesn't know, the four beside it
    // fill in.
    if (place.content == CellContent::Translucent && share < 1)
    {
        LightSum around = { 0, 0, 0 };
        float warmest = 0;
        for (uint i = 0; i < 4; i++)
        {
            uint3 beside = quarterBlocks;
            beside[i < 2 ? sides.x : sides.y] += (i % 2 == 0 ? 1 : -1) * int(cellSize);

            CachedLight cached = CacheCell(beside, level, place.normal, place.content).load(maxAge);
            around.add(cached, cached.warmth());
            warmest = max(warmest, cached.warmth());
        }

        float missing = (1 - min(sum.weight, 1)) * warmest;
        sum.light += around.light * missing / max(around.weight, 1e-6);
        sum.sun += around.sun * missing / max(around.weight, 1e-6);
        sum.weight += missing;
        share = max(share, warmest);
    }

    return { sum.light / max(sum.weight, 1e-6), sum.sun / max(sum.weight, 1e-6), share };
}

// A sharp change of cell size draws an arc across a mirror. Blend only where both levels receive samples.
public SmoothLight smoothLight(CachePlace place)
{
    uint level = levelAt(place.position);
    uint across = levelAcross(place.position, level);
    SmoothLight here = smoothLightAt(place, level, ~0u);
    if (level == across)
        return here;

    SmoothLight there = smoothLightAt(place, across, HISTORY_FRAMES);
    uint boundary = min(level, across);
    float distance = abs(length(place.position) - levelDistances()[boundary]);
    float width = LEVEL_OVERLAP[boundary];
    float weight = 0.5 * (1 - smoothstep(0, width, distance));
    float other = weight * there.share;
    float blend = other / max((1 - weight) * here.share + other, 1e-6);
    // A cold level should not dilute a warm one with vanilla light. Ease out before the second lookup stops.
    float share = max(here.share, there.share * (1 - smoothstep(width * 0.5, width, distance)));
    return { lerp(here.light, there.light, blend), lerp(here.sun, there.sun, blend), share };
}

// What the table keeps of a cell, 16 bytes: both lights as half floats, a sample count and the last frame.
public struct CacheEntry
{
    static const uint SAMPLES_BITS = 16;
    static const uint SAMPLES_MASK = (1u << SAMPLES_BITS) - 1;
    static const uint FRAME_MASK = 0xFFFF;

    public float3 direct;
    public float3 indirect;
    public uint samples;
    uint latestFrame;

    public __init(uint4 words)
    {
        float2 middle = unpackHalf2x16ToFloat(words.y);
        direct = float3(unpackHalf2x16ToFloat(words.x), middle.x);
        indirect = float3(middle.y, unpackHalf2x16ToFloat(words.z));
        samples = words.w & SAMPLES_MASK;
        latestFrame = words.w >> SAMPLES_BITS;
    }

    public __init(float3 direct, float3 indirect, uint samples)
    {
        this.direct = direct;
        this.indirect = indirect;
        this.samples = samples;
        this.latestFrame = frame.frameIndex & FRAME_MASK;
    }

    public uint4 packed()
    {
        return uint4(packHalf2x16(direct.xy), packHalf2x16(float2(direct.z, indirect.x)), packHalf2x16(indirect.yz),
            samples | latestFrame << SAMPLES_BITS);
    }

    public uint age()
    {
        return (frame.frameIndex - latestFrame) & FRAME_MASK;
    }
};
