// Turns the exposed HDR picture with the camera (see FrameWarp.java). The eye stays where it is, so every
// ray that the turned camera sends into the traced picture comes from there, and no surface gets in front of another.
// What comes into view at the edges was not traced. Most of it is in the last picture if the camera turns back, and
// the rest is made up from what is next to it.
// frame.pictureSize is that of the traced pictures, which may be larger than the display. A pixel covers the same angle
// in both. Their depths have frame.size, which is smaller with an upscaler.
import common.frame;
import post.sharp_sample;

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
// Exposed light in gamma space. Negative alpha marks the debug tint for display_mapping.slang.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> turnedPicture;
[[vk::binding(6, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> turnedDepth;

static const float NEAR_PLANE = 1;
static const float FAR_PLANE = 0;

// Over how many pixels one source of color fades into another.
static const float FEATHER_PIXELS = 12;
static const int PREVIOUS_DEPTH_STEPS = 3;

// Where a point of the turned view is in another one. Far outside of it, in the right direction, if it is behind it.
float2 projectedUv(float4x4 turnedToOther, float2 ndc, float depth)
{
    float4 clip = mul(turnedToOther, float4(ndc, depth, 1));
    return clip.xy / max(clip.w, 1e-3) * 0.5 + 0.5;
}

// The reverse-Z depth in the turned view of what another one shows at a pixel.
float turnedDepthOf(float4x4 otherToTurned, Texture2D<float> depths, float2 uv)
{
    uint2 pixel = pixelAt(uv);
    float depth = depths[pixel];
    // The sky stays as far away as anything can be.
    if (depth <= 0)
        return 0;

    float4 clip = mul(otherToTurned, float4(uv * 2 - 1, depth, 1));
    return clip.w > 0 ? saturate(clip.z / clip.w) : 0;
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
    found.weight = saturate(min(inside.x, inside.y) / FEATHER_PIXELS);
    return found;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= warp.shownSize))
        return;

    float2 ndc = (pixel + 0.5) / warp.shownSize * 2 - 1;
    float2 uv = projectedUv(warp.turnedToTraced, ndc, NEAR_PLANE);
    float2 edgeUv = saturate(uv);
    float2 size = frame.pictureSize;
    // In pixels of the traced picture, like all lengths here.
    float2 beyond = (uv - edgeUv) * size;
    float outside = length(beyond);
    if (outside == 0)
    {
        turnedPicture[pixel] = float4(sampleSharp(tracedPicture, uv, size), 1);
        turnedDepth[pixel] = turnedDepthOf(warp.tracedToTurned, tracedDepth, uv);
        return;
    }

    float2 outward = beyond / outside;
    outside = min(outside, size.x);
    // Goes on past the edge with what is inside of it, mirrored and stretched to twice its size.
    float2 sourceUv = saturate(edgeUv - outward * outside * 0.5 / size);
    float3 color = tracedPicture.SampleLevel(sourceUv, 0).rgb;
    float depth = turnedDepthOf(warp.tracedToTurned, tracedDepth, sourceUv);

    PreviousSample previous = findInPrevious(ndc);
    previous.weight *= saturate(outside / FEATHER_PIXELS);
    if (previous.weight > 0)
        color = lerp(color, sampleSharp(previousPicture, previous.uv, size), previous.weight);
    if (previous.weight > 0.5)
        depth = previous.depth;

    // Apply the diagnostic colors after tone mapping. An unturned picture has nonnegative FXAA luma here.
    float tint = outside < 2 ? -3 : -1 - previous.weight;
    turnedPicture[pixel] = float4(color, warp.tintsEdges != 0 ? tint : 1);
    turnedDepth[pixel] = depth;
}
