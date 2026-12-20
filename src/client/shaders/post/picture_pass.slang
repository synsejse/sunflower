// One triangle replaces the main target's color and reverse-Z depth before vanilla draws overlays.
import post.display_mapping;
import post.grading;

[[vk::binding(0)]] Texture2D<float> tracedDepth;
[[vk::binding(1)]] Sampler2D<float4> picture;

// 52 bytes, written by HdrOutput.show.
struct PictureSettings
{
    OutputSettings output;
    uint2 displaySize;
    uint2 pictureSize;
    uint mapped;
};
[[vk::push_constant]] ConstantBuffer<PictureSettings> settings;

struct Corner
{
    float4 position : SV_Position;
    float2 uv : TEXCOORD0;
};

[shader("vertex")]
Corner vertexMain(uint vertex : SV_VulkanVertexID)
{
    // One triangle that covers the screen.
    float2 corner = float2((vertex << 1) & 2, vertex & 2);
    return { float4(corner * 2 - 1, 0, 1), corner };
}

struct Pixel
{
    float4 color : SV_Target;
    float depth : SV_Depth;
};

[shader("fragment")]
Pixel fragmentMain(Corner corner)
{
    uint2 pixel = uint2(corner.position.xy);
    uint2 margin = (settings.pictureSize - settings.displaySize) / 2;
    float2 uv = corner.uv;
    if (any(margin != 0))
        uv = (corner.position.xy + margin) / settings.pictureSize;

    uint2 depthSize;
    tracedDepth.GetDimensions(depthSize.x, depthSize.y);
    Pixel result;
    result.depth = tracedDepth.Load(int3(min(uint2(uv * depthSize), depthSize - 1), 0));

    if (settings.mapped != 0)
    {
        result.color = picture.SampleLevel((pixel + 0.5) / settings.displaySize, 0);
    }
    else
    {
        float3 color = displayColor(picture, settings.output, pixel, settings.displaySize);
        result.color = float4(color + dither(pixel, settings.output.ditherFrame), 1);
    }
    return result;
}
