// Temporal anti-aliasing: each frame sends its camera rays through other points of the pixels, and this averages them.
// What has moved is looked up where it was. What has changed is told by the colors around it: an average that none of
// them could explain is pulled back to them.
//
// Works on linear light, but weighs it as if it was mapped to the display already. A single bright sample would otherwise
// outweigh all others.
import common.color;
import common.frame;
import common.math;

[[vk::binding(0, 1)]] Texture2D<float4> sceneImage;
[[vk::binding(1, 1)]] Texture2D<float> viewZImage;
[[vk::binding(2, 1)]] Texture2D<float4> motionVectorImage;
// Last frame's output, bilinear.
[[vk::binding(3, 1)]] Sampler2D<float4> history;
// Linear light, and how many frames it is made of.
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> smoothOutput;

static const float MAX_FRAMES = 24;
// How many standard deviations the average may be off the colors around it. Less removes more of what trails behind
// moving things, more keeps leaves and fine textures from shimmering. Things that move get less.
static const float STILL_DEVIATIONS = 2.5;
static const float MOVING_DEVIATIONS = 1.25;
// In pixels per frame, where moving begins to count in full.
static const float MOVING_PIXELS = 8;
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
    return float3(dot(color, float3(0.25, 0.5, 0.25)), 0.5 * (color.r - color.b), dot(color, float3(-0.25, 0.5, -0.25)));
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
    // Of the nearest surface. Its edges have to move along with it.
    float2 motion;

    __init(uint2 pixel)
    {
        float4 colorSum = 0;
        float3 sum = 0;
        float3 squareSum = 0;
        float nearestZ = -1e30;
        uint2 nearest = pixel;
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

                float viewZ = viewZImage[neighbour];
                if (viewZ > nearestZ)
                {
                    nearestZ = viewZ;
                    nearest = neighbour;
                }
            }
        }
        color = colorSum.rgb / colorSum.a;
        mean = sum / 9;
        deviation = sqrt(max(squareSum / 9 - mean * mean, 0));
        motion = motionVectorImage[nearest].xy;
    }
};

// Catmull-Rom, as in frame_warp_pass.slang. A linear filter would blur the average a little more with each frame.
float3 sampleHistory(float2 uv)
{
    float2 position = uv * frame.size;
    float2 center = floor(position - 0.5) + 0.5;
    float2 f = position - center;

    float2 before = f * (-0.5 + f * (1 - 0.5 * f));
    float2 first = 1 + f * f * (1.5 * f - 2.5);
    float2 second = f * (0.5 + f * (2 - 1.5 * f));
    float2 after = f * f * (0.5 * f - 0.5);
    float2 middle = first + second;

    float2 uvBefore = (center - 1) / frame.size;
    float2 uvMiddle = (center + second / middle) / frame.size;
    float2 uvAfter = (center + 2) / frame.size;

    float4 sum = float4(history.SampleLevel(uvMiddle, 0).rgb, 1) * middle.x * middle.y;
    sum += float4(history.SampleLevel(float2(uvMiddle.x, uvBefore.y), 0).rgb, 1) * middle.x * before.y;
    sum += float4(history.SampleLevel(float2(uvMiddle.x, uvAfter.y), 0).rgb, 1) * middle.x * after.y;
    sum += float4(history.SampleLevel(float2(uvBefore.x, uvMiddle.y), 0).rgb, 1) * before.x * middle.y;
    sum += float4(history.SampleLevel(float2(uvAfter.x, uvMiddle.y), 0).rgb, 1) * after.x * middle.y;
    return max(sum.rgb / sum.a, 0);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    Neighbourhood now = Neighbourhood(pixel);
    float3 color = now.color;
    float frames = 1;

    float2 prevUv = pixelUv(pixel) + now.motion;
    if (frame.has(Kept::Picture) && all(prevUv > 0) && all(prevUv < 1))
    {
        float3 previous = toYCoCg(compress(sampleHistory(prevUv)));
        float movement = saturate(length(now.motion * frame.size) / MOVING_PIXELS);
        float3 reach = now.deviation * lerp(STILL_DEVIATIONS, MOVING_DEVIATIONS, movement) + 1e-4;
        float3 offset = previous - now.mean;
        float3 excess = abs(offset) / reach;
        float overshoot = max(max3(excess.x, excess.y, excess.z), 1);
        previous = now.mean + offset / overshoot;

        frames = min(history.SampleLevel(prevUv, 0).a + 1, MAX_FRAMES);
        // Catches up with what is new instead of fading to it.
        frames = min(frames, lerp(FRAMES_AFTER_CHANGE, MAX_FRAMES, 1 / overshoot));
        color = lerp(previous, color, 1 / frames);
    }
    smoothOutput[pixel] = roundToHalf(float4(storableLight(expand(max(fromYCoCg(color), 0))), frames));
}
