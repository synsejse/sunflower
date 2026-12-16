// Turns the light that the last frame has found for each cell of the radiance cache into its entry, lets in new cells
// and drops those that no ray has met for a while.
import common.color;
import common.frame;
import lighting.radiance_cache.radiance_cache;

[[vk::binding(0, 1)]] RWByteAddressBuffer entries;
[[vk::binding(1, 1)]] RWByteAddressBuffer samples;

// The history of a cell counts as at most so many samples, or as so many frames like the latest if that is more. Cells
// on screen get many samples a frame, so they follow a change of light within a fraction of a second.
static const uint HISTORY_SAMPLES = 48;
static const uint HISTORY_FRAMES = 12;
// The same for CacheEntry.recentDirect.
static const uint RECENT_SAMPLES = 12;
static const uint RECENT_FRAMES = 3;
// A cell whose direct light has fallen to less than this share of its average has lost a lamp or the sun.
static const float LOST_LIGHT = 1.0 / 3;
// Direct light below this share of the indirect light hardly matters to a cell, whether it is lost or not.
static const float MIN_DIRECT_SHARE = 0.1;
// Frames without a sample. CacheEntry.age can't count further than 127.
static const uint EVICTION_AGE = 100;
// A thread for each bucket. Dispatched as an image of 256 x 256.
static const uint BUCKETS_PER_ROW = 256;

float3 averageAt(uint address, uint count)
{
    return samples.Load3(address) / (SUM_SCALE * count);
}

void resolve(uint slot, uint tag, uint count)
{
    uint entryAddress = ENTRIES + slot * ENTRY_BYTES;
    if (count == 0)
    {
        if (CacheEntry(entries.Load4(entryAddress)).age() > EVICTION_AGE)
            entries.Store(slot * 4, 0u);
        return;
    }

    uint sumsAddress = SUMS + slot * SUMS_BYTES;
    // Some gave up after they had counted themselves in.
    count = min(count, MAX_FRAME_SAMPLES);
    float3 direct = averageAt(sumsAddress, count);
    float3 indirect = averageAt(sumsAddress + 12, count);
    samples.Store3(sumsAddress, uint3(0));
    samples.Store3(sumsAddress + 12, uint3(0));

    uint total = 1;
    float recentDirect = luminance(direct);
    if (tag != 0)
    {
        CacheEntry previous = CacheEntry(entries.Load4(entryAddress));
        uint history = min(previous.samples, max(HISTORY_SAMPLES, HISTORY_FRAMES * count));
        uint recentHistory = min(previous.samples, max(RECENT_SAMPLES, RECENT_FRAMES * count));
        direct = lerp(previous.direct, direct, float(count) / (history + count));
        indirect = lerp(previous.indirect, indirect, float(count) / (history + count));
        recentDirect = lerp(previous.recentDirect, recentDirect, float(count) / (recentHistory + count));

        // Surfaces that light each other would keep the light of a lamp for seconds after it is gone. So they start
        // over and stay cold for long enough that all of them forget it, for which each frame counts as one sample.
        total = history + (previous.samples < WARM_SAMPLES ? 1 : count);
        float average = luminance(direct);
        if (recentDirect < LOST_LIGHT * average && average > MIN_DIRECT_SHARE * luminance(indirect))
            total = 0;
    }
    else
    {
        entries.Store(slot * 4, samples.Load(CLAIMS + slot * 4));
        samples.Store(CLAIMS + slot * 4, 0u);
    }

    CacheEntry entry = CacheEntry(direct, indirect, recentDirect, min(total, CacheEntry.MAX_SAMPLES));
    entries.Store4(entryAddress, entry.packed());
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 thread : SV_DispatchThreadID)
{
    uint firstSlot = (thread.y * BUCKETS_PER_ROW + thread.x) * BUCKET_SLOTS;
    for (uint slot = firstSlot; slot < firstSlot + BUCKET_SLOTS; slot += 4)
    {
        uint4 tags = entries.Load4(slot * 4);
        uint4 counts = samples.Load4(COUNTS + slot * 4);
        if (any(counts != 0))
            samples.Store4(COUNTS + slot * 4, uint4(0));

        for (uint i = 0; i < 4; i++)
        {
            if (tags[i] != 0 || counts[i] != 0)
                resolve(slot + i, tags[i], counts[i]);
        }
    }
}
