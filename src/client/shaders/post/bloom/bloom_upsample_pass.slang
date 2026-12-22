// Mixes the bloom of the next smaller level into a level, blurred with the eight samples that go with
// bloom_downsample_pass.slang.

[[vk::binding(0, 1)]] Sampler2D<float3> smallerLevel;
[[vk::binding(1, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> level;

// The part of the light that goes on to the smaller levels, from each one. More of it makes a wider glow.
static const float SPREAD = 0.65;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    level.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    float2 uv = (pixel + 0.5) / size;
    float2 offset = 1.0 / size;
    float3 sum = 0;
    for (int side = -1; side <= 1; side += 2)
    {
        sum += smallerLevel.SampleLevel(uv + float2(side * 2, 0) * offset, 0);
        sum += smallerLevel.SampleLevel(uv + float2(0, side * 2) * offset, 0);
        sum += smallerLevel.SampleLevel(uv + float2(side, side) * offset, 0) * 2;
        sum += smallerLevel.SampleLevel(uv + float2(side, -side) * offset, 0) * 2;
    }
    level[pixel] = lerp(level[pixel], sum / 12, SPREAD);
}
