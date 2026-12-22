// Reads an image between its texels without blurring it.
module sharp_sample;

// Catmull-Rom, which keeps edges as sharp as they are, where a linear filter softens them a little more every time.
// 9 linear reads take in the 16 texels that it needs. The 4 at the corners hardly count and are left out.
public float3 sampleSharp(Sampler2D<float4> image, float2 uv, float2 size)
{
    float2 position = uv * size;
    float2 center = floor(position - 0.5) + 0.5;
    float2 f = position - center;

    float2 before = f * (-0.5 + f * (1 - 0.5 * f));
    float2 first = 1 + f * f * (1.5 * f - 2.5);
    float2 second = f * (0.5 + f * (2 - 1.5 * f));
    float2 after = f * f * (0.5 * f - 0.5);
    float2 middle = first + second;

    float2 uvBefore = (center - 1) / size;
    float2 uvMiddle = (center + second / middle) / size;
    float2 uvAfter = (center + 2) / size;

    float4 sum = float4(image.SampleLevel(uvMiddle, 0).rgb, 1) * middle.x * middle.y;
    sum += float4(image.SampleLevel(float2(uvMiddle.x, uvBefore.y), 0).rgb, 1) * middle.x * before.y;
    sum += float4(image.SampleLevel(float2(uvMiddle.x, uvAfter.y), 0).rgb, 1) * middle.x * after.y;
    sum += float4(image.SampleLevel(float2(uvBefore.x, uvMiddle.y), 0).rgb, 1) * before.x * middle.y;
    sum += float4(image.SampleLevel(float2(uvAfter.x, uvMiddle.y), 0).rgb, 1) * after.x * middle.y;
    // It can overshoot below black.
    return max(sum.rgb / sum.a, 0);
}
