// Average the light covered by each texel of the next smaller bloom level.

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

    uint2 sourceSize;
    largerLevel.GetDimensions(sourceSize.x, sourceSize.y);
    bool2 odd = sourceSize > size * 2;
    float2 uv = (pixel + 0.5) / size;
    if (!any(odd))
    {
        levelOutput[pixel] = largerLevel.SampleLevel(uv, 0);
        return;
    }

    // Halving 2N+1 texels into N covers three per output. A single bilinear sample can miss a moving
    // light entirely. Give the outer texels their covered shares (N-i)/(2N+1) and (i+1)/(2N+1)
    // with two equally weighted bilinear samples, leaving the rest for the middle texel.
    float2 middle = pixel * 2 + 1.5;
    float2 low = select(odd, (middle - 2.0 * (size - pixel) / sourceSize) / sourceSize, uv);
    float2 high = select(odd, (middle + 2.0 * (pixel + 1) / sourceSize) / sourceSize, uv);
    float4 sum = largerLevel.SampleLevel(low, 0) + largerLevel.SampleLevel(high, 0);
    if (all(odd))
        sum += largerLevel.SampleLevel(float2(low.x, high.y), 0) + largerLevel.SampleLevel(float2(high.x, low.y), 0);

    levelOutput[pixel] = sum * (all(odd) ? 0.25 : 0.5);
}
