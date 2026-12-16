// Makes a level of the bloom's pyramid from the next larger one, the way graphics drivers make mips.

[[vk::binding(0, 1)]] Sampler2D<float4> largerLevel;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> levelOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    levelOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    levelOutput[pixel] = largerLevel.SampleLevel((pixel + 0.5) / size, 0);
}
