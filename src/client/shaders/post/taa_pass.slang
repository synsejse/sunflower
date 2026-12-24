// Temporal anti-aliasing: each frame sends its camera rays through other points of the pixels, and this averages them.
// What has moved is looked up where it was. What has changed is told by the colors around it: an average that none of
// them could explain is pulled back to them.
//
// Works on linear light, but weighs it as if it was mapped to the display already. A single bright sample would
// otherwise outweigh all others.
import common.color;
import common.frame;
import post.sharp_sample;

[[vk::binding(0, 1)]] Texture2D<float4> sceneImage;
[[vk::binding(1, 1)]] Texture2D<float4> pictureMotion;
// Last frame's output, bilinear.
[[vk::binding(2, 1)]] Sampler2D<float4> history;
// Linear light, and how many frames it is made of.
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> smoothOutput;
// How fast something moves there by itself, whatever the camera does: Target.ANTI_ALIASED_SPEED.
[[vk::binding(4, 1)]] Texture2D<float> prevSpeed;
[[vk::binding(5, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> speedOutput;

static const float MAX_FRAMES = 24;
// How many standard deviations the average may be off the colors around it. Less removes more of what trails behind
// moving things, more keeps leaves and fine textures from shimmering. Things that move get less.
static const float STILL_DEVIATIONS = 2.5;
static const float MOVING_DEVIATIONS = 1.25;
// In pixels per frame, where moving begins to count in full.
static const float MOVING_PIXELS = 8;
// The fastest that prevSpeed can hold, in pixels per frame.
static const float MAX_SPEED = 16;
// Of an average that had to be pulled back all the way.
static const float FRAMES_AFTER_CHANGE = 6;
// Of the bell curve that weighs the samples around the middle of a pixel, by the square of their distance in pixels.
static const float SAMPLE_FALLOFF = 2.0;

float3 compress(float3 light)
{
    return light / (1 + luma(light));
}

float3 expand(float3 compressed)
{
    return compressed / max(1 - luma(compressed), 1e-4);
}

// Brightness and two differences of color, along which colors differ the least from each other.
float3 toYCoCg(float3 color)
{
    float brightness = dot(color, float3(0.25, 0.5, 0.25));
    return float3(brightness, 0.5 * (color.r - color.b), dot(color, float3(-0.25, 0.5, -0.25)));
}

float3 fromYCoCg(float3 color)
{
    float withoutGreen = color.x - color.z;
    return float3(withoutGreen + color.y, color.x + color.z, withoutGreen - color.y);
}

// What a pixel and its neighbours show this frame, compressed and as YCoCg.
struct Neighbourhood
{
    // In the middle of the pixel.
    float3 color;
    float3 mean;
    float3 deviation;
    // Target.PICTURE_MOTION of the nearest surface. Its edges have to move along with it.
    float4 motion;

    __init(uint2 pixel)
    {
        float4 colorSum = 0;
        float3 sum = 0;
        float3 squareSum = 0;
        float nearestZ = -1e30;
        motion = 0;
        for (int y = -1; y <= 1; y++)
        {
            for (int x = -1; x <= 1; x++)
            {
                uint2 neighbour = uint2(clamp(int2(pixel) + int2(x, y), 0, int2(frame.size) - 1));
                float3 color = toYCoCg(compress(sceneImage[neighbour].rgb));
                float2 offset = float2(x, y) + frame.jitter * frame.size;
                colorSum += float4(color, 1) * exp(-SAMPLE_FALLOFF * dot(offset, offset));
                sum += color;
                squareSum += color * color;

                float4 sampleMotion = pictureMotion[neighbour];
                if (sampleMotion.z > nearestZ)
                {
                    nearestZ = sampleMotion.z;
                    motion = sampleMotion;
                }
            }
        }
        color = colorSum.rgb / colorSum.a;
        mean = sum / 9;
        deviation = sqrt(max(squareSum / 9 - mean * mean, 0));
    }

    // In pixels per frame.
    float speed(uint2 pixel)
    {
        if (motion.w != MOTION_DYNAMIC)
            return 0;

        float3 position = reconstructPosition(steadyCameraRay(pixel), motion.z);
        return min(length((motion.xy - staticMotion(position)) * frame.size), MAX_SPEED);
    }
};

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    Neighbourhood now = Neighbourhood(pixel);
    float3 color = now.color;
    float frames = 1;

    float2 prevUv = pixelUv(pixel) + now.motion.xy;
    if (frame.has(Kept::Picture) && isOnScreen(prevUv))
    {
        float3 previous = toYCoCg(compress(sampleSharp(history, prevUv, frame.size)));
        float movement = saturate(length(now.motion.xy * frame.size) / MOVING_PIXELS);
        float3 reach = now.deviation * lerp(STILL_DEVIATIONS, MOVING_DEVIATIONS, movement) + 1e-4;
        float3 offset = previous - now.mean;
        float3 excess = abs(offset) / reach;
        float overshoot = max(max3(excess.x, excess.y, excess.z), 1);
        previous = now.mean + offset / overshoot;

        frames = min(history.SampleLevel(prevUv, 0).a + 1, MAX_FRAMES);
        // Catches up with what is new instead of fading to it.
        frames = min(frames, lerp(FRAMES_AFTER_CHANGE, MAX_FRAMES, 1 / overshoot));
        // What moved here is gone. On a rough background its colors could pass for some of this.
        if (now.motion.w != MOTION_DYNAMIC)
            frames = lerp(frames, 1, saturate(prevSpeed[pixelAt(prevUv)] * MAX_SPEED));
        color = lerp(previous, color, 1 / frames);
    }
    speedOutput[pixel] = now.speed(pixel) / MAX_SPEED;
    smoothOutput[pixel] = roundToHalf(float4(storableLight(expand(max(fromYCoCg(color), 0))), frames));
}
