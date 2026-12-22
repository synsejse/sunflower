// Turns the light that the last frame has found for each cell of the radiance cache into its entry, lets in new cells
// and drops those that no path has met for a while.
import common.frame;
import lighting.radiance_cache.radiance_cache;

[[vk::binding(0, 1)]] RWByteAddressBuffer entries;
[[vk::binding(1, 1)]] RWByteAddressBuffer samples;

// How many frames a cell averages over, or how many samples if it gets less than one a frame.
static const uint HISTORY_FRAMES = 32;
// With Feature.RadianceStyleReuse.
static const uint RADIANCE_STYLE_HISTORY_FRAMES = 64;
// Frames without a sample.
static const uint EVICTION_AGE = 100;
// RadianceCache.SLOTS_PER_ROW. Consecutive threads in a group read consecutive tags and counts.
static const uint SLOTS_PER_ROW = 1024;
static const uint GROUP_SIDE = 8;

void resolve(uint slot, uint tag, uint count)
{
    uint entryAddress = ENTRIES + slot * ENTRY_BYTES;
    if (count == 0)
    {
        if (CacheEntry(entries.Load3(entryAddress)).age() > EVICTION_AGE)
            entries.Store(slot * 4, 0u);
        return;
    }

    uint sumAddress = SUMS + slot * SUM_BYTES;
    // Paths beyond MAX_FRAME_SAMPLES counted themselves in without adding to the sum.
    count = min(count, MAX_FRAME_SAMPLES);
    float3 light = samples.Load3(sumAddress) / (SUM_SCALE * count);
    samples.Store3(sumAddress, uint3(0));

    uint total = count;
    if (tag != 0)
    {
        CacheEntry previous = CacheEntry(entries.Load3(entryAddress));
        uint historyFrames = frame.has(Feature::RadianceStyleReuse) ? RADIANCE_STYLE_HISTORY_FRAMES : HISTORY_FRAMES;
        total += previous.samples - previous.samples / (historyFrames + 1);
        light = lerp(previous.light, light, float(count) / total);
    }
    else
    {
        entries.Store(slot * 4, samples.Load(CLAIMS + slot * 4));
        samples.Store(CLAIMS + slot * 4, 0u);
    }
    entries.Store3(entryAddress, CacheEntry(light, total).packed());
}

[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 group : SV_GroupID, uint index : SV_GroupIndex)
{
    uint slot = (group.y * SLOTS_PER_ROW + group.x * GROUP_SIDE) * GROUP_SIDE + index;
    uint tag = entries.Load(slot * 4);
    uint count = samples.Load(COUNTS + slot * 4);
    if (count != 0)
        samples.Store(COUNTS + slot * 4, 0u);
    if (tag != 0 || count != 0)
        resolve(slot, tag, count);
}
