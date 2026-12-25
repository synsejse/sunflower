// Cloud marching adapted from Complementary Shaders. Averaging the cloud layer separately before compositing
// keeps the surfaces in front of it sharp.
//
// A thread has a block of 2x2 pixels. All of them take over what was there last frame, moved along with the clouds, and
// one after the other adds a march to it. Where too little of the past still holds, they all march. Threads of their own
// for each pixel would leave three quarters of the GPU's lanes waiting for the rest. Traces nothing.
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import common.noise;
import sky.cloud_history;
import sky.clouds;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
[[vk::binding(1, 1)]] Texture2D<float4> prevCloudsImage;
[[vk::binding(2, 1)]] Texture2D<uint> prevRecordImage;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> cloudsOutput;
[[vk::binding(4, 1)]] [[vk::image_format("r32ui")]] RWTexture2D<uint> recordOutput;

// ScreenPass.Shader.CAMERA_CLOUDS has the same.
static const uint BLOCK_SIZE = 2;
static const uint BLOCK_PIXELS = BLOCK_SIZE * BLOCK_SIZE;
// Which pixel of a block it is in each of four frames. Diagonal neighbours follow each other. spatiotemporalNoise then
// moves on by 0.619 each time, close to the golden ratio, which spreads a pixel's samples evenly.
static const uint TURNS[BLOCK_PIXELS] = { 0, 3, 1, 2 };
// Marches that the past may count for. More would be smoother, but slower to notice changes.
static const uint MAX_SAMPLES = 16;
// What a pixel shows is at least the average of so many. One that hasn't as many from the past marches in every frame.
static const uint MIN_SAMPLES = 4;
// If more of the world's time has passed within a frame, someone has set the clock. The sun may only follow later.
static const float MAX_SECONDS_PASSED = 1;
// Neighbours count for this much at least, as they are all there is where a leaf has just moved out of the way.
static const float MIN_TAP_WEIGHT = 1e-3;
// For how many pixels of PreviousPlace.spread all marches of the past may count together. Flying past the clouds would
// otherwise draw them out into streaks.
static const float MAX_SPREAD = 8;
// The past is averaged over up to so many pixels of it, as no single one is the right one.
static const float MAX_BLUR = 8;
// The same as MAX_SPREAD for the blocks that the camera has moved within the clouds. What it leaves behind no longer
// covers the rest.
static const float MAX_BLOCKS_INSIDE = 2.5;
// The same for Frame.cloudLightChange. The light of a whole day passes unnoticed, while a shower leaves 4 to 12
// marches.
static const float MAX_LIGHT_CHANGE = 0.025;
// How far into the clouds a ray gets if nothing is known about them yet.
static const float TYPICAL_DEPTH = 96;
// More than this is as good as no clouds.
static const float MAX_TRANSMITTANCE = 0.999;

// A pixel's camera ray and the part of it that lies in the clouds.
struct View
{
    uint2 pixel;
    CloudRay ray;
    CloudSpan span;

    __init(uint2 pixel)
    {
        this.pixel = pixel;
        float viewZ = viewZImage[pixel];
        float3 direction = cameraRay(pixel);
        float distance = rayDistance(direction, viewZ);
        float border = frame.has(Feature::Fog) ? borderOpacity(direction * distance) : 0;
        ray = cameraCloudRay(direction, distance, viewZ == SKY_VIEW_Z ? 1 : border);
        span = cloudSpan(ray);
    }

    CloudView cloudView()
    {
        return CloudView(ray.surfaceDistance, span.end, ray.skyShare);
    }
};

struct PixelClouds
{
    CloudLayer layer;
    uint samples;

    static PixelClouds none()
    {
        return { CloudLayer.none(), 0 };
    }

    void store(uint2 pixel, CloudView view)
    {
        cloudsOutput[pixel] = roundToHalf(float4(layer.air.light, layer.air.transmittance.x));
        recordOutput[pixel] = CloudRecord(layer.distance, samples, view).pack();
    }
};

// Where the clouds at a distance along a pixel's ray were last frame.
struct PreviousPlace
{
    float2 uv;
    // How much nearer the camera has come to them.
    float approach;
    // By how many pixels the camera's way has moved them against those a step further along the ray. Both show in the
    // same pixel, so that the place is right for neither.
    float spread;
    // How far the camera has moved within the clouds, in blocks.
    float blocksInside;

    __init(View view, float along)
    {
        float distance = max(along, 1);
        float3 offset = view.ray.direction * distance;
        float3 drift = float3(0, 0, CLOUD_BLOCKS_PER_SECOND * frame.cloudSecondsPassed);
        float3 way = frame.eye + frame.cameraDelta - drift - frame.prevEye;
        float3 prevOffset = offset + way;
        float3 prevDirection = normalize(prevOffset);

        // The difference to where the ray is now, as it may sway under water.
        float2 motion = clipUv(mul(frame.prevWorldToClip, float4(frame.prevEye + prevDirection, 1)))
            - clipUv(mul(frame.worldToClip, float4(frame.eye + view.ray.direction, 1)));
        uv = pixelUv(view.pixel) + motion;
        approach = length(prevOffset) - distance;
        spread = length(cross(way, view.ray.direction)) * (1 / distance - 1 / (distance + CLOUD_STEP_BLOCKS))
            / frame.pixelSpread;
        blocksInside = view.span.start > 0 ? 0 : length(way);
    }

    // How many marches of the past may count.
    uint maxSamples()
    {
        float samples = min(MAX_SPREAD / max(spread, 1e-3), MAX_BLOCKS_INSIDE / max(blocksInside, 1e-3));
        // The same light for all pixels.
        samples = min(samples, MAX_LIGHT_CHANGE / max(frame.cloudLightChange, 1e-6));
        return uint(min(samples, MAX_SAMPLES));
    }
};

// What the same clouds looked like last frame, without samples where nothing has seen them.
PixelClouds previousClouds(View view)
{
    // The layer is so thin that this comes close. What was there then knows better.
    float along = min(0.5 * (view.span.start + view.span.end), view.span.start + TYPICAL_DEPTH);
    PreviousPlace place = PreviousPlace(view, along);
    if (!isOnScreen(place.uv))
        return PixelClouds.none();

    CloudRecord known = CloudRecord(prevRecordImage[pixelAt(place.uv)]);
    if (isCloudDistance(known.distance))
    {
        // They all start within the length of a step.
        place = PreviousPlace(view, min(known.distance + 0.5 * CLOUD_STEP_BLOCKS, view.span.end));
        if (!isOnScreen(place.uv))
            return PixelClouds.none();
    }

    uint maxSamples = place.maxSamples();
    if (maxSamples == 0)
        return PixelClouds.none();

    CloudView cloudView = view.cloudView();
    float2 position = place.uv * frame.size - 0.5;
    // 1 weighs the four nearest as a linear filter does.
    float width = clamp(place.spread, 1, MAX_BLUR);
    float4 cloudsSum = 0;
    float samplesSum = 0;
    float weightSum = 0;
    float distanceSum = 0;
    float distanceWeight = 0;
    for (uint i = 0; i < 4; i++)
    {
        float2 toTap = width * (float2(i & 1, i >> 1) - 0.5);
        int2 tap = int2(floor(position + 0.5 + toTap));
        int2 texel = clamp(tap, 0, int2(frame.size) - 1);
        CloudRecord record = CloudRecord(prevRecordImage[texel]);
        if (record.samples == 0 || !record.view.isLike(cloudView))
            continue;

        float2 weights = 1 - abs(tap - position) / width;
        float weight = max(weights.x * weights.y, MIN_TAP_WEIGHT);
        cloudsSum += prevCloudsImage[texel] * weight;
        samplesSum += record.samples * weight;
        weightSum += weight;
        if (isCloudDistance(record.distance))
        {
            distanceSum += record.distance * weight;
            distanceWeight += weight;
        }
    }
    if (weightSum == 0)
        return PixelClouds.none();

    float4 clouds = cloudsSum / weightSum;
    float distance = distanceWeight > 0
        ? max(distanceSum / distanceWeight - place.approach, 0)
        : CloudLayer.none().distance;
    uint samples = min(uint(samplesSum / weightSum + 0.5), maxSamples);
    return { { AirLayer(clouds.rgb, clouds.a), distance }, samples };
}

// Adds a march to what is known already, or more where that is little.
PixelClouds addMarches(View view, PixelClouds previous, uint minSamples)
{
    uint marches = clamp(int(minSamples) - int(previous.samples), 1, int(view.span.marches()));
    float noise = spatiotemporalNoise(view.pixel, frame.frameIndex).x;
    CloudLayer current = marchClouds(view.ray, marches, noise);
    if (previous.samples == 0)
        return { current, marches };

    PixelClouds result;
    result.samples = min(previous.samples + marches, MAX_SAMPLES);
    float share = float(marches) / result.samples;
    result.layer.air.light = lerp(previous.layer.air.light, current.air.light, share);
    result.layer.air.transmittance = lerp(previous.layer.air.transmittance, current.air.transmittance, share);

    // The first clouds that any march has met, slowly forgotten. Many meet none at their edges.
    float previousDistance = previous.layer.distance;
    result.layer.distance = isCloudDistance(current.distance) && isCloudDistance(previousDistance)
        ? min(current.distance, lerp(previousDistance, current.distance, share))
        : min(current.distance, previousDistance);
    if (result.layer.air.transmittance.x > MAX_TRANSMITTANCE)
        result.layer.distance = CloudLayer.none().distance;
    return result;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 block : SV_DispatchThreadID)
{
    // None show through what fogs up the whole view. Under water they may only show through its surface, which the
    // composite pass knows about.
    bool seesOut = frame.cameraMedium == Medium::Air || frame.cameraMedium == Medium::Water;
    bool hasHistory = frame.has(Kept::Clouds) && abs(frame.cloudSecondsPassed) <= MAX_SECONDS_PASSED
        && frame.cloudLightChange <= MAX_LIGHT_CHANGE;
    uint turn = TURNS[frame.frameIndex % BLOCK_PIXELS];

    // Which pixels have to march, one bit for each. Marching only afterwards lets all threads do so at once.
    uint pending = 0;
    for (uint i = 0; i < BLOCK_PIXELS; i++)
    {
        uint2 pixel = block * BLOCK_SIZE + uint2(i % BLOCK_SIZE, i / BLOCK_SIZE);
        if (any(pixel >= frame.size))
            continue;

        View view = View(pixel);
        if (!seesOut || view.span.isEmpty() || any(pixel != frame.tracedPixel(pixel)))
        {
            cloudsOutput[pixel] = float4(0, 0, 0, 1);
            recordOutput[pixel] = EMPTY_RECORD;
            continue;
        }

        PixelClouds previous = PixelClouds.none();
        if (hasHistory)
            previous = previousClouds(view);
        if (i == turn || previous.samples < MIN_SAMPLES)
            pending |= 1 << i;
        else
            previous.store(pixel, view.cloudView());
    }

    while (pending != 0)
    {
        uint i = firstbitlow(pending);
        pending &= pending - 1;

        View view = View(block * BLOCK_SIZE + uint2(i % BLOCK_SIZE, i / BLOCK_SIZE));
        PixelClouds previous = PixelClouds.none();
        if (hasHistory)
            previous = previousClouds(view);
        addMarches(view, previous, hasHistory ? MIN_SAMPLES : MAX_MARCHES).store(view.pixel, view.cloudView());
    }
}
