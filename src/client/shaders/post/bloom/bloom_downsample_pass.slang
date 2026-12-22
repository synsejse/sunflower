// Halves a level of the bloom into the next one with five samples that overlap those of the neighbours, so that a small
// light glows steadily while it moves (Bjørge, "Bandwidth-Efficient Rendering", 2015).

[[vk::binding(0, 1)]] Sampler2D<float3> largerLevel;
[[vk::binding(1, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> levelOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    levelOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float2 uv = (pixel + 0.5) / size;
    float2 offset = 0.5 / size;
    float3 sum = largerLevel.SampleLevel(uv, 0) * 4;
    sum += largerLevel.SampleLevel(uv + offset, 0);
    sum += largerLevel.SampleLevel(uv - offset, 0);
    sum += largerLevel.SampleLevel(uv + float2(offset.x, -offset.y), 0);
    sum += largerLevel.SampleLevel(uv + float2(-offset.x, offset.y), 0);
    levelOutput[pixel] = sum / 8;
}
