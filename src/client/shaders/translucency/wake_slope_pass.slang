// Draws what wakes.slang looks up from the water as wake_step_pass.slang has left it.
import translucency.wake_field;
import translucency.wakes;

[[vk::binding(0, 1)]] ConstantBuffer<WakeFrame> wakes;
// The members of Water.
[[vk::binding(1, 1)]] Texture2D<float4> waterImage;
// Those of Wake.
[[vk::binding(2, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> wakeOutput;

// The waves would hardly stand out from those that the water has by itself.
static const float EMPHASIS = 2;
// Steeper water would turn away from whoever looks at it.
static const float MAX_SLOPE = 0.7;

// Frames come in between the steps.
float heightAt(int2 cell)
{
    float4 texel = waterImage[cell];
    return texel.x + texel.y * wakes.secondsAhead;
}

float heightNextTo(float here, int2 cell)
{
    return wakes.isWater(cell) ? heightAt(cell) : here;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 cell : SV_DispatchThreadID)
{
    // Water meets walls at a right angle, so the last cell before one may be mixed with a level one.
    if (!wakes.isWater(cell))
    {
        wakeOutput[cell] = 0;
        return;
    }

    float here = heightAt(cell);
    float west = heightNextTo(here, int2(cell) - int2(1, 0));
    float east = heightNextTo(here, int2(cell) + int2(1, 0));
    float north = heightNextTo(here, int2(cell) - int2(0, 1));
    float south = heightNextTo(here, int2(cell) + int2(0, 1));
    float2 slope = float2(east - west, south - north) / (2 * CELL_BLOCKS) * EMPHASIS;
    slope /= sqrt(1 + dot(slope, slope) / (MAX_SLOPE * MAX_SLOPE));
    float bend = (west + east + north + south - 4 * here) / (CELL_BLOCKS * CELL_BLOCKS);
    wakeOutput[cell] = float4(slope, bend, waterImage[cell].z);
}
