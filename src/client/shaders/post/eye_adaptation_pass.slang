// Measures how bright the picture is and lets the exposure follow that slowly, as eyes do. A single group.
import common.color;
import common.frame;
import common.noise;
import post.post_settings;
import sky.atmosphere;

[[vk::binding(1, 1)]] Texture2D<float4> sceneImage;
// The exposure as a power of 2, see adaptedExposure. Keeps the last frame's until this one's is there.
[[vk::binding(2, 1)]] RWStructuredBuffer<float> adaptation;

static const uint RANDOM_STREAM = 9;
static const uint GROUP_SIZE = 16;
// Each thread looks at so many places in either direction, spread evenly over the picture.
static const uint THREAD_PLACES = 4;

// The histogram of brightness, in powers of 2.
static const uint BINS = 64;
static const float DARKEST = -12;
static const float BRIGHTEST = 6;
static const float FULL_WEIGHT = 256;
// The edges of the picture count for this much of its middle.
static const float EDGE_WEIGHT = 0.25;
// What is darker or brighter than this share of the picture doesn't count, so that neither the corners of a room nor
// the lamp in it decide for all of it.
static const float DARK_SHARE = 0.3;
static const float BRIGHT_SHARE = 0.95;

// The usual brightness of some surroundings, which all colors are made for. They keep the exposure as it is.
static const float USUAL_BY_DAY = -1.2;
static const float USUAL_AT_NIGHT = -4.7;
static const float USUAL_WITHOUT_SKY = -3.5;
static const float USUAL_IN_NETHER = -5;
static const float USUAL_IN_END = -3;
// How much darker rain makes the day, and a thunderstorm on top of that.
static const float RAIN_DARKENING = 1.1;
static const float THUNDER_DARKENING = 0.9;
// Both times the strength. More darkening would turn snow gray.
static const float MAX_DARKENING = 1;
static const float MAX_BRIGHTENING = 4.5;
// Until half of the way is done. Eyes get used to light faster than to the dark.
static const float DARKENING_SECONDS = 0.35;
static const float BRIGHTENING_SECONDS = 1.1;

groupshared uint histogram[BINS];

void addPlace(uint2 place, inout Random random)
{
    // Only what the display shows counts, not the margin around it.
    float2 shown = (place + random.next2()) / (GROUP_SIZE * THREAD_PLACES);
    float2 uv = 0.5 + (shown - 0.5) / post.overscan;
    float3 light = sceneImage[min(uint2(uv * frame.pictureSize), frame.pictureSize - 1)].rgb;

    float brightness = log2(max(luminance(light), exp2(DARKEST)));
    float bin = (brightness - DARKEST) / (BRIGHTEST - DARKEST) * BINS;
    float fromMiddle = saturate(2 * length(shown - 0.5));
    uint weight = uint(lerp(1, EDGE_WEIGHT, smoothstep(0, 1, fromMiddle)) * FULL_WEIGHT);
    InterlockedAdd(histogram[clamp(int(bin), 0, int(BINS) - 1)], weight);
}

// The average brightness of what counts.
float measuredBrightness()
{
    float total = 0;
    for (uint bin = 0; bin < BINS; bin++)
        total += histogram[bin];

    float darkEnd = total * DARK_SHARE;
    float brightEnd = total * BRIGHT_SHARE;
    float passed = 0;
    float sum = 0;
    for (uint bin = 0; bin < BINS; bin++)
    {
        float counted = max(min(passed + histogram[bin], brightEnd) - max(passed, darkEnd), 0);
        sum += counted * (bin + 0.5);
        passed += histogram[bin];
    }
    return DARKEST + sum / (brightEnd - darkEnd) / BINS * (BRIGHTEST - DARKEST);
}

float usualBrightness()
{
    switch (frame.dimension)
    {
    case Dimension::Nether:
        return USUAL_IN_NETHER;
    case Dimension::End:
        return USUAL_IN_END + log2(endBrightness());
    default:
        float byDay = USUAL_BY_DAY - RAIN_DARKENING * frame.rainFactor - THUNDER_DARKENING * frame.thunderFactor;
        return lerp(USUAL_WITHOUT_SKY, lerp(USUAL_AT_NIGHT, byDay, frame.sunVisibility), frame.cameraSkyLight);
    }
}

// How much darker the night is because the player wants it to be, in powers of 2. Eyes don't get used to that.
float wantedDarkness()
{
    static const float LEAST_LIGHT = 0.01;
    return -2.2 * log2(max(skyPalette.nightLight, LEAST_LIGHT)) * frame.cameraSkyLight;
}

[shader("compute")]
[numthreads(GROUP_SIZE, GROUP_SIZE, 1)]
void main(uint2 thread : SV_GroupThreadID, uint index : SV_GroupIndex)
{
    if (index < BINS)
        histogram[index] = 0;
    GroupMemoryBarrierWithGroupSync();

    Random random = Random(thread, frame.frameIndex, RANDOM_STREAM);
    for (uint y = 0; y < THREAD_PLACES; y++)
        for (uint x = 0; x < THREAD_PLACES; x++)
            addPlace(thread * THREAD_PLACES + uint2(x, y), random);
    GroupMemoryBarrierWithGroupSync();

    if (index != 0)
        return;

    // Lightning is over before anyone gets used to it.
    bool isFirst = post.secondsPassed < 0 || !frame.has(Feature::History);
    if (frame.lightningLight > 0 && !isFirst)
        return;

    // Someone who sees next to nothing can't get used to it either.
    float sight = 1 - max(frame.blindness, frame.darkness);
    float missing = usualBrightness() - measuredBrightness();
    missing = missing > 0 ? max(missing - wantedDarkness(), 0) : missing;
    float target = clamp(missing, -MAX_DARKENING, MAX_BRIGHTENING) * post.eyeAdaptation * sight;
    float previous = adaptation[0];
    float halfLife = target < previous ? DARKENING_SECONDS : BRIGHTENING_SECONDS;
    adaptation[0] = isFirst ? target : lerp(target, previous, exp2(-post.secondsPassed / halfLife));
}
