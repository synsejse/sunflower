// Moves the waves of wakes.slang on by one step: each cell is pulled towards the height of its neighbours, so that a
// wave runs on in all directions, and is thrown back by the shore.
import translucency.wake_field;
import translucency.wakes;

struct Constants
{
    // Which one of the frame it is.
    uint step;
};
[[vk::push_constant]] ConstantBuffer<Constants> constants;

[[vk::binding(0, 1)]] ConstantBuffer<WakeFrame> wakes;
// The members of Water.
[[vk::binding(1, 1)]] Texture2D<float4> waterImage;
[[vk::binding(2, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> nextWater;

// In blocks per second. Waves about a block wide run as fast on deep water.
static const float WAVE_SPEED = 1.8;
// Per second, of what makes a wave go on, and of its height.
static const float DRAG = 0.3;
static const float SINKING = 0.15;
// Waves as narrow as a cell would never leave it. This evens them out, in square blocks per second.
static const float SMOOTHING = 0.03;
// Waves die down over so many cells at the edge of the square, which nothing may be thrown back from.
static const float EDGE_CELLS = 40;
static const float EDGE_DRAG = 8;
// Waves that are steeper than this break.
static const float BREAKING_SLOPE = 0.35;
// What moves faster than this into or out of the water, in blocks per second, beats air into it.
static const float BEATING_SPEED = 0.4;
static const float FOAM_PER_SECOND = 6;
static const float FOAM_SECONDS = 2;

Water waterAt(int2 cell)
{
    // The first step finds the water where the square was last.
    if (constants.step == 0)
        cell += wakes.shift;
    if (any(cell < 0) || any(cell >= int(WAKE_CELLS)))
        return Water.calm();
    float4 texel = waterImage[cell];
    return { texel.x, texel.y, texel.z };
}

// That of a neighbour, or `here` where there is no water: a wave rises there as it does at a wall.
Water nextTo(Water here, int2 cell)
{
    return wakes.isWater(cell) ? waterAt(cell) : here;
}

// How deep the hollow is that something leaves here.
float hollow(float2 position, float2 middle, float depth, float radius)
{
    float2 offset = (position - middle) / radius;
    return depth * exp(-dot(offset, offset));
}

// How much what moves through the water raises it: as much as its hollow was deeper before this step.
float pushedUp(float2 position)
{
    float start = float(constants.step) / wakes.steps;
    float end = float(constants.step + 1) / wakes.steps;
    float push = 0;
    for (uint i = 0; i < wakes.stirCount; i++)
    {
        Stir stir = wakes.stirs[i];
        push += hollow(position, lerp(stir.before, stir.now, start),
                    lerp(stir.depthBefore, stir.depthNow, start), stir.radius)
            - hollow(position, lerp(stir.before, stir.now, end),
                    lerp(stir.depthBefore, stir.depthNow, end), stir.radius);
    }
    return push;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 cell : SV_DispatchThreadID)
{
    if (!wakes.isWater(cell))
    {
        nextWater[cell] = 0;
        return;
    }

    Water here = waterAt(cell);
    Water west = nextTo(here, int2(cell) - int2(1, 0));
    Water east = nextTo(here, int2(cell) + int2(1, 0));
    Water north = nextTo(here, int2(cell) - int2(0, 1));
    Water south = nextTo(here, int2(cell) + int2(0, 1));

    static const float PER_AREA = 1 / (CELL_BLOCKS * CELL_BLOCKS);
    float heightBend = (west.height + east.height + north.height + south.height - 4 * here.height) * PER_AREA;
    float riseBend = (west.rise + east.rise + north.rise + south.rise - 4 * here.rise) * PER_AREA;
    float2 toEdge = min(float2(cell), WAKE_CELLS - 1 - float2(cell));
    float edge = saturate(1 - min(toEdge.x, toEdge.y) / EDGE_CELLS);
    float drag = DRAG + EDGE_DRAG * edge * edge;

    Water next;
    next.rise = here.rise + STEP_SECONDS * (WAVE_SPEED * WAVE_SPEED * heightBend + SMOOTHING * riseBend);
    next.rise *= exp(-drag * STEP_SECONDS);
    next.height = (here.height + STEP_SECONDS * next.rise) * exp(-SINKING * STEP_SECONDS);
    float push = pushedUp((float2(cell) + 0.5) * CELL_BLOCKS);
    next.height += push;

    float2 slope = float2(east.height - west.height, south.height - north.height) / (2 * CELL_BLOCKS);
    float breaking = saturate(length(slope) / BREAKING_SLOPE - 1)
        + saturate(abs(push) / STEP_SECONDS / BEATING_SPEED - 1);
    float foam = 0.8 * here.foam + 0.05 * (west.foam + east.foam + north.foam + south.foam);
    next.foam = saturate(foam * exp(-STEP_SECONDS / FOAM_SECONDS) + STEP_SECONDS * FOAM_PER_SECOND * breaking);
    nextWater[cell] = float4(next.height, next.rise, next.foam, 0);
}
