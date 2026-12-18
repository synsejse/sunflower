// Copies the traced reverse-Z depth to vanilla's depth attachment (see DepthCopyPass): pixel for pixel, or each pixel from
// the one it lies in if an upscaler has left the depth smaller than the picture.

[[vk::binding(0)]] Texture2D<float> tracedDepth;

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
    return tracedDepth.Load(int3(min(uint2(corner.uv * size), size - 1), 0));
}
