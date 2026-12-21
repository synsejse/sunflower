// Average the light covered by each texel of the next smaller bloom level.

[[vk::binding(0, 1)]] Sampler2D<float3> largerLevel;
[[vk::binding(1, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> levelOutput;

[[vk::binding(2, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> smallerOutput;

static const uint GROUP_SIDE = 8;
groupshared float3 level[GROUP_SIDE][GROUP_SIDE];

float3 downsample(uint2 pixel, uint2 size)
{
    uint2 sourceSize;
    largerLevel.GetDimensions(sourceSize.x, sourceSize.y);
    bool2 odd = sourceSize > size * 2;
    float2 uv = (pixel + 0.5) / size;
    if (!any(odd))
        return largerLevel.SampleLevel(uv, 0);

    // Halving 2N+1 texels into N covers three per output. A single bilinear sample can miss a moving
    // light entirely. Give the outer texels their covered shares (N-i)/(2N+1) and (i+1)/(2N+1)
    // with two equally weighted bilinear samples, leaving the rest for the middle texel.
    float2 middle = pixel * 2 + 1.5;
    float2 low = select(odd, (middle - 2.0 * (size - pixel) / sourceSize) / sourceSize, uv);
    float2 high = select(odd, (middle + 2.0 * (pixel + 1) / sourceSize) / sourceSize, uv);
    float3 sum = largerLevel.SampleLevel(low, 0) + largerLevel.SampleLevel(high, 0);
    if (all(odd))
        sum += largerLevel.SampleLevel(float2(low.x, high.y), 0) + largerLevel.SampleLevel(float2(high.x, low.y), 0);

    return sum * (all(odd) ? 0.25 : 0.5);
}

[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 pixel : SV_DispatchThreadID, uint2 local : SV_GroupThreadID)
{
    uint2 size, smaller;
    levelOutput.GetDimensions(size.x, size.y);
    smallerOutput.GetDimensions(smaller.x, smaller.y);
    float3 light = 0;
    if (all(pixel < size))
    {
        light = downsample(pixel, size);
        levelOutput[pixel] = light;
    }

    // Only an even level has every 2 by 2 footprint inside a single group.
    if (all(size == smaller))
        return;
    level[local.y][local.x] = f16tof32(f32tof16(light));
    GroupMemoryBarrierWithGroupSync();
    if (all(pixel < size) && all((local & 1) == 0))
    {
        float3 sum = level[local.y][local.x] + level[local.y][local.x + 1]
            + level[local.y + 1][local.x] + level[local.y + 1][local.x + 1];
        smallerOutput[pixel / 2] = sum * 0.25;
    }
}
