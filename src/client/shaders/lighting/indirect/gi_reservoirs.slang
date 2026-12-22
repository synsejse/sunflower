// RTXDI's reservoirs of indirect light. For #include and not a module, like RTXDI's own headers: these take the buffer
// from RTXDI_GI_RESERVOIR_BUFFER, which the pass has to define before.
#include <Rtxdi/Utils/RandomSamplerState.hlsli>
#include <Rtxdi/GI/Reservoir.hlsli>

// The buffer holds two arrays of them, as many as FrameTargets.GI_RESERVOIR_ARRAYS: what this frame has found so far,
// and what the spatial pass makes of it, which the next frame starts from.
static const uint FOUND_RESERVOIRS = 0;
static const uint KEPT_RESERVOIRS = 1;

RTXDI_ReservoirBufferParameters reservoirLayout()
{
    static const uint BLOCK_RESERVOIRS = RTXDI_RESERVOIR_BLOCK_SIZE * RTXDI_RESERVOIR_BLOCK_SIZE;
    uint2 blocks = (frame.size + RTXDI_RESERVOIR_BLOCK_SIZE - 1) / RTXDI_RESERVOIR_BLOCK_SIZE;
    return { blocks.x * BLOCK_RESERVOIRS, blocks.x * blocks.y * BLOCK_RESERVOIRS };
}
