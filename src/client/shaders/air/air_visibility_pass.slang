// All slices of an air column use the same neighbourhood of reach values.
import air.air_grid;

[[vk::binding(0, 1)]] Texture2D<float> reachImage;
[[vk::binding(1, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> visibilityOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 column : SV_DispatchThreadID)
{
    if (any(column >= gridColumns()))
        return;

    float reach = 0;
    for (int y = -1; y <= 1; y++)
        for (int x = -1; x <= 1; x++)
            reach = max(reach, reachImage[clamp(int2(column) + int2(x, y), 0, int2(gridColumns()) - 1)]);
    visibilityOutput[column] = reach;
}
