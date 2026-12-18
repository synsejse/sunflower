// Turns the finished picture after the camera has turned on (see FrameWarp.java). The eye stays where it is, so every
// ray that the turned camera sends into the traced picture comes from there, and no surface gets in front of another.
// What comes into view at the edges was not traced. Most of it is in the last picture if the camera turns back, and
// the rest is made up from what is next to it. The player's hands stay where they are on screen, and what they have
// hidden is made up as well.
// frame.pictureSize is that of the traced pictures, which may be larger than the display. A pixel covers the same angle
// in both. Their depths have frame.size, which is smaller with an upscaler.
import common.frame;

// FrameWarpPass.record writes this, 272 bytes. All matrices go from clip space to clip space.
struct Warp
{
    float4x4 turnedToTraced;
    float4x4 tracedToTurned;
    // These two also span the way that the camera has moved since the last picture. Undefined without one.
    float4x4 turnedToPrevious;
    float4x4 previousToTurned;
    uint hasPrevious;
    uint tintsEdges;
    // Of the turned picture, which is what the display shows.
    uint2 shownSize;
};

[[vk::binding(0, 1)]] ConstantBuffer<Warp> warp;
[[vk::binding(1, 1)]] Sampler2D<float4> tracedPicture;
[[vk::binding(2, 1)]] Texture2D<float> tracedDepth;
[[vk::binding(3, 1)]] Sampler2D<float4> previousPicture;
[[vk::binding(4, 1)]] Texture2D<float> previousDepth;
[[vk::binding(5, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> turnedPicture;
[[vk::binding(6, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> turnedDepth;

static const float NEAR_PLANE = NEAR_PLANE_DEPTH;
static const float FAR_PLANE = 0;

// Over how many pixels one source of color fades into another.
static const float FEATHER_PIXELS = 12;
static const int PREVIOUS_DEPTH_STEPS = 3;

// How far from a hand its color still gets into samples, in pixels of the depth.
static const int HAND_EDGE = 2;
static const int HAND_STEPS = 16;

// No farther apart than 2 pixels, or noise in the picture turns into patterns.
static const int BLUR_TAPS_PER_SIDE = 10;
static const float MAX_BLUR_PIXELS = 20;
// For hands, in case that there is nothing else.
static const float MIN_BLUR_WEIGHT = 1e-4;
// How much darker made up edges get, and how far out.
static const float EDGE_DIMMING = 0.2;
static const float EDGE_DIMMING_PIXELS = 300;

// Where a point of the turned view is in another one. Far outside of it, in the right direction, if it is behind it.
float2 projectedUv(float4x4 turnedToOther, float2 ndc, float depth)
{
    float4 clip = mul(turnedToOther, float4(ndc, depth, 1));
    return clip.xy / max(clip.w, 1e-3) * 0.5 + 0.5;
}

// The reverse-Z depth in the turned view of what another one shows at a pixel.
float turnedDepthOf(float4x4 otherToTurned, Texture2D<float> depths, float2 uv)
{
    uint2 pixel = min(uint2(saturate(uv) * frame.size), frame.size - 1);
    float depth = depths[pixel];
    // The sky stays as far away as anything can be.
    if (depth <= 0)
        return 0;

    float4 clip = mul(otherToTurned, float4(uv * 2 - 1, depth, 1));
    return clip.w > 0 ? saturate(clip.z / clip.w) : 0;
}

bool isHandAt(Texture2D<float> depths, int2 pixel)
{
    return depths[clamp(pixel, 0, int2(frame.size) - 1)] >= NEAR_PLANE;
}

// Whether a sample here would have the color of a hand in it.
bool touchesHand(Texture2D<float> depths, float2 uv)
{
    int2 pixel = int2(uv * frame.size);
    return isHandAt(depths, pixel) || isHandAt(depths, pixel + int2(HAND_EDGE, 0))
        || isHandAt(depths, pixel - int2(HAND_EDGE, 0)) || isHandAt(depths, pixel + int2(0, HAND_EDGE))
        || isHandAt(depths, pixel - int2(0, HAND_EDGE));
}

// Where to look instead of at a hand at `uv`: past its edge on the way to `openUv`, which the hand doesn't hide, and as
// far from that as `uv` is.
float2 besideHand(float2 uv, float2 openUv)
{
    for (int i = 1; i < HAND_STEPS; i++)
    {
        float2 edgeUv = lerp(uv, openUv, float(i) / HAND_STEPS);
        if (touchesHand(tracedDepth, edgeUv))
            continue;

        float2 mirroredUv = saturate(2 * edgeUv - uv);
        return touchesHand(tracedDepth, mirroredUv) ? edgeUv : mirroredUv;
    }
    return openUv;
}

// Catmull-Rom: unlike a linear filter, it keeps the edges of pixels as sharp as they are. Samples between texels get the
// 16 that it needs in 9 reads, and the 4 at the corners hardly count and are left out.
float3 sharpSample(Sampler2D<float4> picture, float2 uv)
{
    float2 position = uv * frame.pictureSize;
    float2 center = floor(position - 0.5) + 0.5;
    float2 f = position - center;

    float2 before = f * (-0.5 + f * (1 - 0.5 * f));
    float2 first = 1 + f * f * (1.5 * f - 2.5);
    float2 second = f * (0.5 + f * (2 - 1.5 * f));
    float2 after = f * f * (0.5 * f - 0.5);
    float2 middle = first + second;

    float2 uvBefore = (center - 1) / frame.pictureSize;
    float2 uvMiddle = (center + second / middle) / frame.pictureSize;
    float2 uvAfter = (center + 2) / frame.pictureSize;

    float4 sum = float4(picture.SampleLevel(uvMiddle, 0).rgb, 1) * middle.x * middle.y;
    sum += float4(picture.SampleLevel(float2(uvMiddle.x, uvBefore.y), 0).rgb, 1) * middle.x * before.y;
    sum += float4(picture.SampleLevel(float2(uvMiddle.x, uvAfter.y), 0).rgb, 1) * middle.x * after.y;
    sum += float4(picture.SampleLevel(float2(uvBefore.x, uvMiddle.y), 0).rgb, 1) * before.x * middle.y;
    sum += float4(picture.SampleLevel(float2(uvAfter.x, uvMiddle.y), 0).rgb, 1) * after.x * middle.y;
    return saturate(sum.rgb / sum.a);
}

// Goes on past the edge with what is inside of it, mirrored and stretched to twice its size. Blurring it along the
// edge keeps single pixels from turning into streaks.
float3 madeUp(float2 sourceUv, float2 outward, float outside)
{
    float radius = min(outside * 0.2, MAX_BLUR_PIXELS);
    float2 step = float2(-outward.y, outward.x) * radius / BLUR_TAPS_PER_SIDE / frame.pictureSize;

    float4 sum = 0;
    for (int i = -BLUR_TAPS_PER_SIDE; i <= BLUR_TAPS_PER_SIDE; i++)
    {
        float distance = float(i) / BLUR_TAPS_PER_SIDE;
        float2 uv = sourceUv + step * i;
        float weight = touchesHand(tracedDepth, uv) ? MIN_BLUR_WEIGHT : exp(-2 * distance * distance);
        sum += float4(tracedPicture.SampleLevel(uv, 0).rgb, 1) * weight;
    }
    return sum.rgb / sum.a * (1 - EDGE_DIMMING * smoothstep(0, EDGE_DIMMING_PIXELS, outside));
}

struct PreviousSample
{
    float2 uv;
    float depth;
    // 0 where the last picture doesn't show this.
    float weight;
};

// The camera may have moved since the last picture, so where to look depends on how far away that is which is found
// there.
PreviousSample findInPrevious(float2 ndc)
{
    PreviousSample found = { 0, FAR_PLANE, 0 };
    if (warp.hasPrevious == 0)
        return found;

    for (int i = 0; i < PREVIOUS_DEPTH_STEPS; i++)
    {
        float2 uv = projectedUv(warp.turnedToPrevious, ndc, found.depth);
        found.depth = turnedDepthOf(warp.previousToTurned, previousDepth, uv);
    }
    found.uv = projectedUv(warp.turnedToPrevious, ndc, found.depth);

    float2 inside = min(found.uv, 1 - found.uv) * frame.pictureSize;
    found.weight = touchesHand(previousDepth, found.uv) ? 0 : saturate(min(inside.x, inside.y) / FEATHER_PIXELS);
    return found;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= warp.shownSize))
        return;

    // Where this pixel would be without a turn. The margin is the same on both sides, see FrameWarp.tracedPixels.
    uint2 stillPixel = pixel + (frame.pictureSize - warp.shownSize) / 2;
    if (isHandAt(tracedDepth, tracedPixel(stillPixel)))
    {
        turnedPicture[pixel] = float4(tracedPicture.Load(int3(stillPixel, 0)).rgb, 1);
        turnedDepth[pixel] = NEAR_PLANE;
        return;
    }

    float2 ndc = (pixel + 0.5) / warp.shownSize * 2 - 1;
    float2 uv = projectedUv(warp.turnedToTraced, ndc, NEAR_PLANE);
    float2 stillUv = (stillPixel + 0.5) / frame.pictureSize;
    if (all(saturate(uv) == uv) && any(abs(uv - stillUv) * frame.pictureSize > 0.5) && touchesHand(tracedDepth, uv))
        uv = besideHand(uv, stillUv);
    float2 edgeUv = saturate(uv);
    float2 size = frame.pictureSize;
    // In pixels of the traced picture, like all lengths here.
    float2 beyond = (uv - edgeUv) * size;
    float outside = length(beyond);
    if (outside == 0)
    {
        turnedPicture[pixel] = float4(sharpSample(tracedPicture, uv), 1);
        turnedDepth[pixel] = turnedDepthOf(warp.tracedToTurned, tracedDepth, uv);
        return;
    }

    float2 outward = beyond / outside;
    outside = min(outside, size.x);
    float2 sourceUv = saturate(edgeUv - outward * outside * 0.5 / size);
    float3 color = madeUp(sourceUv, outward, outside);
    float depth = turnedDepthOf(warp.tracedToTurned, tracedDepth, sourceUv);

    PreviousSample previous = findInPrevious(ndc);
    previous.weight *= saturate(outside / FEATHER_PIXELS);
    if (previous.weight > 0)
        color = lerp(color, sharpSample(previousPicture, previous.uv), previous.weight);
    if (previous.weight > 0.5)
        depth = previous.depth;

    if (warp.tintsEdges != 0)
    {
        // White where the traced picture ends, cyan for the last picture, magenta for what is made up.
        float3 tint = lerp(float3(1, 0, 1), float3(0, 1, 1), previous.weight);
        color = outside < 2 ? 1 : lerp(color, tint, 0.45);
    }

    turnedPicture[pixel] = float4(color, 1);
    turnedDepth[pixel] = depth;
}
