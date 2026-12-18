// What FSR frame generation gets to know about the picture that the display shows (see FrameGenerator.java): how deep
// everything in it is, and where it was in the picture of the frame before. The traced depth and motion vectors are of
// the traced pictures, each of which frame_warp_pass.slang may have turned by another angle since.
// frame.pictureSize is that of the traced pictures, and their depths and motion vectors have frame.size.
import common.frame;

// GenerationInputsPass.record writes this, 208 bytes. All matrices go from clip space to clip space. Depth doesn't
// decide where something ends up on screen with them, as each pair of views shares an eye.
struct Shown
{
    float4x4 shownToTraced;
    float4x4 tracedToShown;
    // Of the frame before.
    float4x4 previousTracedToShown;
    uint2 shownSize;
};

[[vk::binding(0, 1)]] ConstantBuffer<Shown> shown;
[[vk::binding(1, 1)]] Texture2D<float> tracedDepth;
[[vk::binding(2, 1)]] Texture2D<float4> tracedMotion;
[[vk::binding(3, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> shownDepth;
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> shownMotion;

static const float NEAR_PLANE = 1;

float2 otherUv(float4x4 toOther, float2 uv)
{
    float4 clip = mul(toOther, float4(uv * 2 - 1, NEAR_PLANE, 1));
    return clip.xy / max(clip.w, 1e-3) * 0.5 + 0.5;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= shown.shownSize))
        return;

    float2 uv = (pixel + 0.5) / shown.shownSize;
    float2 tracedUv = otherUv(shown.shownToTraced, uv);
    // What the warp shows beyond the edge of the traced picture is as deep as the edge and moves like it.
    uint2 traced = min(uint2(saturate(tracedUv) * frame.size), frame.size - 1);

    float depth = tracedDepth[traced];
    if (depth > 0)
    {
        float4 clip = mul(shown.tracedToShown, float4(tracedUv * 2 - 1, depth, 1));
        depth = clip.w > 0 ? saturate(clip.z / clip.w) : 0;
    }
    shownDepth[pixel] = depth;

    float2 previousUv = otherUv(shown.previousTracedToShown, tracedUv + tracedMotion[traced].xy);
    shownMotion[pixel] = float4(previousUv - uv, 0, 0);
}
