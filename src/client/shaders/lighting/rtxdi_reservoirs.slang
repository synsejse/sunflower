// Where RTXDI's reservoirs of a pixel are. For #include and not a module, like RTXDI's own headers: a pass includes
// this first, defines the buffer that they are in, and includes RTXDI's shaders for emissive blocks or indirect light.
#include <Rtxdi/Utils/RandomSamplerState.hlsli>
#include <Rtxdi/Utils/ReservoirAddressing.hlsli>

// A buffer holds two arrays of them, as many as FrameTargets.RESERVOIR_ARRAYS: what this frame has found so far, and
// what the spatial pass makes of it, which the next frame starts from.
static const uint FOUND_RESERVOIRS = 0;
static const uint KEPT_RESERVOIRS = 1;

RTXDI_ReservoirBufferParameters reservoirLayout()
{
    static const uint BLOCK_RESERVOIRS = RTXDI_RESERVOIR_BLOCK_SIZE * RTXDI_RESERVOIR_BLOCK_SIZE;
    uint2 blocks = (frame.size + RTXDI_RESERVOIR_BLOCK_SIZE - 1) / RTXDI_RESERVOIR_BLOCK_SIZE;
    return { blocks.x * BLOCK_RESERVOIRS, blocks.x * blocks.y * BLOCK_RESERVOIRS };
}

// Whether RTXDI's boiling filters work here. They keep a sum per subgroup in memory that only has room for those of 32
// threads or more, as AMD and NVIDIA have. With smaller ones they drop samples at random.
bool hasBoilingFilter()
{
    return WaveGetLaneCount() >= 32;
}
