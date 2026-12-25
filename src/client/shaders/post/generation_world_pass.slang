// What FSR frame generation gets to know about the picture that the display shows (see FrameGenerator.java): how deep
// everything in it is, and where it was in the picture of the frame before. The traced depth and motion vectors are of
// the traced pictures, each of which frame_warp_pass.slang may have turned by another angle since.
// frame.pictureSize is that of the traced pictures, and their depths and motion vectors have frame.size.
import common.frame;
import post.turned_view;

// GenerationInputsPass.record writes this, 208 bytes. Each pair of views shares an eye.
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
[[vk::binding(4, 1)]] [[vk::image_format("rg16f")]] RWTexture2D<float2> shownMotion;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= shown.shownSize))
        return;

    float2 uv = (pixel + 0.5) / shown.shownSize;
    float2 tracedUv = projectedUv(shown.shownToTraced, uv * 2 - 1);
    // What the warp shows beyond the edge of the traced picture is as deep as the edge and moves like it.
    shownDepth[pixel] = turnedDepthOf(shown.tracedToShown, tracedDepth, tracedUv);
    float2 previousTracedUv = tracedUv + tracedMotion[pixelAt(tracedUv)].xy;
    float2 previousUv = projectedUv(shown.previousTracedToShown, previousTracedUv * 2 - 1);
    shownMotion[pixel] = previousUv - uv;
}
