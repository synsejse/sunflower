// Copies the traced reverse-Z depth to vanilla's depth attachment (see DepthCopyPass): pixel for pixel, or each pixel from
// the one it lies in if an upscaler has left the depth smaller than the picture.

[[vk::binding(0)]] Texture2D<float> tracedDepth;

// Full picture dimensions and the overscan on each side, from DepthCopyPass.
struct Crop
{
    uint2 size;
    uint2 margin;
};
[[vk::push_constant]] ConstantBuffer<Crop> crop;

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

[shader("fragment")]
float fragmentMain(Corner corner) : SV_Depth
{
    uint2 size;
    tracedDepth.GetDimensions(size.x, size.y);
    float2 uv = corner.uv;
    if (any(crop.margin != 0))
        uv = (corner.position.xy + crop.margin) / crop.size;
    return tracedDepth.Load(int3(min(uint2(uv * size), size - 1), 0));
}
