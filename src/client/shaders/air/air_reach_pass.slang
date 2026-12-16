// How far the camera can see in each column of air_grid.slang. Traces nothing.
import air.air_grid;
import common.frame;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
// In blocks from the eye.
[[vk::binding(1, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> reachOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 column : SV_DispatchThreadID)
{
    if (any(column >= gridColumns()))
        return;

    float reach = 0;
    for (uint y = 0; y < COLUMN_PIXELS; y++)
    {
        for (uint x = 0; x < COLUMN_PIXELS; x++)
        {
            uint2 pixel = min(column * COLUMN_PIXELS + uint2(x, y), frame.size - 1);
            reach = max(reach, rayDistance(rayThrough(pixelUv(pixel)), viewZImage[pixel]));
        }
    }
    reachOutput[column] = reach;
}
