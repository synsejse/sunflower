// Turns the light that the last frame has found for each cell of the radiance cache into its entry, lets in new cells
// and drops those that no ray has met for a while.
import common.frame;
import lighting.radiance_cache.radiance_cache;

[[vk::binding(0, 1)]] RWByteAddressBuffer entries;
[[vk::binding(1, 1)]] RWByteAddressBuffer samples;

// Keep up to this many frames of samples. A cell that rays seldom reach needs at least this many samples.
static const uint HISTORY_FRAMES = 12;
static const uint HISTORY_SAMPLES = 48;
// Frames without a sample.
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
    float sunlight = samples.Load(sumsAddress + 24) / (SUM_SCALE * count);
    samples.Store3(sumsAddress, uint3(0));
    samples.Store4(sumsAddress + 12, uint4(0));

    uint total = count;
    if (tag != 0)
    {
        CacheEntry previous = CacheEntry(entries.Load4(entryAddress));
        // Age the accumulated weight. A frame with few samples must not throw away those of a well-sampled cell.
        uint history = previous.samples - previous.samples / (HISTORY_FRAMES + 1);
        total += max(history, min(previous.samples, HISTORY_SAMPLES));
        float share = float(count) / total;
        direct = lerp(previous.direct, direct, share);
        indirect = lerp(previous.indirect, indirect, share);
        sunlight = lerp(asfloat(entries.Load(SUNLIGHT + slot * 4)), sunlight, share);
    }
    else
    {
        entries.Store(slot * 4, samples.Load(CLAIMS + slot * 4));
        samples.Store(CLAIMS + slot * 4, 0u);
    }

    CacheEntry entry = CacheEntry(direct, indirect, total);
    entries.Store4(entryAddress, entry.packed());
    entries.Store(SUNLIGHT + slot * 4, asuint(sunlight));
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
