// Copies the traced reverse-Z depth to vanilla's depth attachment, pixel for pixel (see DepthCopyPass).

[[vk::binding(0)]] Texture2D<float> tracedDepth;

[shader("vertex")]
float4 vertexMain(uint vertex : SV_VulkanVertexID) : SV_Position
{
    // One triangle that covers the screen.
    float2 corner = float2((vertex << 1) & 2, vertex & 2);
    return float4(corner * 2 - 1, 0, 1);
}

[shader("fragment")]
float fragmentMain(float4 position : SV_Position) : SV_Depth
{
    return tracedDepth.Load(int3(int2(position.xy), 0));
}
