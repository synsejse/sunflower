// The clouds before each pixel, as camera_clouds_pass.slang leaves them to the composite pass and to itself for the
// next frame.
module cloud_history;
import air.air_layer;
import sky.clouds;

static const uint DISTANCE_BITS = 16;
static const float DISTANCE_STEPS_PER_BLOCK = 12;
// No clouds. Those there are always lie nearer than this, 5461 blocks.
static const uint MAX_DISTANCE_STEPS = (1 << DISTANCE_BITS) - 1;

static const uint SAMPLE_BITS = 5;
static const uint SKY_SHARE_BITS = 4;
static const uint REACH_BITS = 7;
static const uint MAX_SKY_SHARE = (1 << SKY_SHARE_BITS) - 1;
// Nothing hides any of the clouds.
static const uint OPEN_REACH = (1 << REACH_BITS) - 1;
// Steps of 7 %, up to 5800 blocks.
static const float REACH_STEPS_PER_OCTAVE = 10;

// How much of the clouds a pixel gets to see. Only pixels that see about the same can share them: a ray to a mountain
// in the clouds collects fewer than one past it.
public struct CloudView
{
    uint reach;
    uint skyShare;

    // Clouds that end at `spanEnd` and a surface at a distance, which has vanished in the sky by `skyShare`.
    public __init(float surfaceDistance, float spanEnd, float skyShare)
    {
        reach = surfaceDistance > spanEnd
            ? OPEN_REACH
            : uint(clamp(log2(surfaceDistance) * REACH_STEPS_PER_OCTAVE, 1, OPEN_REACH - 1));
        this.skyShare = uint(round(skyShare * MAX_SKY_SHARE));
    }

    __init(uint reach, uint skyShare)
    {
        this.reach = reach;
        this.skyShare = skyShare;
    }

    // One step of either lies within what a single sample is off by.
    public bool isLike(CloudView other)
    {
        bool sharesOpenness = (reach == OPEN_REACH) == (other.reach == OPEN_REACH);
        return sharesOpenness && abs(int(reach) - int(other.reach)) <= 1
            && abs(int(skyShare) - int(other.skyShare)) <= 1;
    }
};

// What Target.CLOUD_RECORD holds about the clouds in Target.CLOUDS.
public struct CloudRecord
{
    // To the first of the clouds.
    public float distance;
    // How many marches the clouds are the average of, 31 at most. 0 if the pixel can't see any.
    public uint samples;
    public CloudView view;

    public __init(float distance, uint samples, CloudView view)
    {
        this.distance = distance;
        this.samples = samples;
        this.view = view;
    }

    public __init(uint packed)
    {
        uint distanceSteps = packed & MAX_DISTANCE_STEPS;
        distance = distanceSteps == MAX_DISTANCE_STEPS
            ? CloudLayer.none().distance
            : distanceSteps / DISTANCE_STEPS_PER_BLOCK;
        samples = packed >> DISTANCE_BITS & ((1 << SAMPLE_BITS) - 1);
        view = CloudView(packed >> (32 - REACH_BITS), packed >> (DISTANCE_BITS + SAMPLE_BITS) & MAX_SKY_SHARE);
    }

    public uint pack()
    {
        uint distanceSteps = uint(min(distance * DISTANCE_STEPS_PER_BLOCK + 0.5, MAX_DISTANCE_STEPS));
        return distanceSteps | samples << DISTANCE_BITS | view.skyShare << (DISTANCE_BITS + SAMPLE_BITS)
            | view.reach << (32 - REACH_BITS);
    }
};

// For pixels that can't see any.
public static const uint EMPTY_RECORD = MAX_DISTANCE_STEPS;

public CloudLayer loadClouds(float4 clouds, uint record)
{
    return { AirLayer(clouds.rgb, clouds.a), CloudRecord(record).distance };
}
