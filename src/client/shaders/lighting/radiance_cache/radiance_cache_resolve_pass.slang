// Turns the light that the last frame has found for each cell of the radiance cache into its entry, lets in new cells
// and drops those that no ray has met for a while.
import common.color;
import common.frame;
import common.math;
import common.noise;
import lighting.radiance_cache.radiance_cache;

[[vk::binding(0, 1)]] RWByteAddressBuffer entries;
[[vk::binding(1, 1)]] RWByteAddressBuffer samples;

// The history of a cell counts as at most so many samples, or as so many frames like the latest if that is more. Cells
// on screen get many samples a frame, so they follow a change of light within a fraction of a second.
static const uint HISTORY_SAMPLES = 48;
static const uint HISTORY_FRAMES = 12;
// The same for CacheEntry.recentShare.
static const uint RECENT_SAMPLES = 12;
static const uint RECENT_FRAMES = 3;
// And times CacheEntry.scatter. Some cells see a lamp with one sample in many, and miss it for a few frames every now
// and then. That doesn't mean that it is gone.
static const float RECENT_SCATTER = 8;
// Of a cell that has just been found.
static const float INITIAL_SCATTER = 4;
static const uint RANDOM_STREAM = 6;
// A cell whose direct light has fallen to less than this share of its average has lost a lamp or the sun.
static const float LOST_LIGHT = 1.0 / 3;
// Direct light below this share of the indirect light hardly matters to a cell, whether it is lost or not.
static const float MIN_DIRECT_SHARE = 0.1;
// Keeps divisions finite. There is nothing to lose in cells that are this dark.
static const float MIN_AVERAGE = 1e-5;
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
    float sunlight = samples.Load(sumsAddress + 24) / (SUM_SCALE * count);
    samples.Store3(sumsAddress, uint3(0));
    samples.Store4(sumsAddress + 12, uint4(0));

    uint total = count;
    bool startsOver = false;
    float recentShare = 1;
    float scatter = INITIAL_SCATTER;
    if (tag != 0)
    {
        CacheEntry previous = CacheEntry(entries.Load4(entryAddress));
        uint history = min(previous.samples, max(HISTORY_SAMPLES, HISTORY_FRAMES * count));
        // Two well-sampled frames with no direct light at all can confirm a loss. Sparse or noisy cells
        // still need the same minimum number of samples, and a partial shadow gets the usual window.
        uint recentFrames = all(direct == 0) ? 1 : RECENT_FRAMES;
        uint recentHistory = max(RECENT_SAMPLES, recentFrames * count);
        recentHistory = min(previous.samples, max(recentHistory, uint(RECENT_SCATTER * previous.scatter)));

        float previousAverage = luminance(previous.direct);
        float recentDirect = previous.recentShare * previousAverage;
        // From the recent light and not the average, or light that goes out would pass for scatter.
        float frameScatter = pow2((luminance(direct) - recentDirect) / max(previousAverage, MIN_AVERAGE)) * count;
        scatter = lerp(previous.scatter, frameScatter, float(count) / (history + count));
        recentDirect = lerp(recentDirect, luminance(direct), float(count) / (recentHistory + count));
        direct = lerp(previous.direct, direct, float(count) / (history + count));
        indirect = lerp(previous.indirect, indirect, float(count) / (history + count));
        sunlight = lerp(asfloat(entries.Load(SUNLIGHT + slot * 4)), sunlight, float(count) / (history + count));

        // Surfaces that light each other would keep the light of a lamp for seconds after it is gone. So they start
        // over and stay cold for long enough that all of them forget it, for which each frame counts as one sample.
        // A cell that has only just been found has nothing to forget, and is warm as soon as it has the samples.
        // Nothing takes its light from water and glass, so their cells have nothing to wait for either. The sun's
        // light inside of water also comes and goes with each sample, which is no reason for its cells to start over.
        bool lightsOthers = contentOf(slot, tag) != CellContent::Translucent;
        startsOver = previous.startsOver;
        total = history + (startsOver ? 1 : count);
        float average = luminance(direct);
        recentShare = recentDirect / max(average, MIN_AVERAGE);
        if (lightsOthers && recentShare < LOST_LIGHT
            && average > max(MIN_DIRECT_SHARE * luminance(indirect), MIN_AVERAGE))
        {
            total = 0;
            startsOver = true;
        }
    }
    else
    {
        entries.Store(slot * 4, samples.Load(CLAIMS + slot * 4));
        samples.Store(CLAIMS + slot * 4, 0u);
    }

    CacheEntry entry = CacheEntry(direct, indirect, recentShare, scatter, total, startsOver);
    Random random = Random(uint2(slot % BUCKETS_PER_ROW, slot / BUCKETS_PER_ROW), frame.frameIndex, RANDOM_STREAM);
    entries.Store4(entryAddress, entry.packed(random.next2()));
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
