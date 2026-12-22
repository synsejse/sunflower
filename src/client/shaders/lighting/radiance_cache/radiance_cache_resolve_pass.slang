// Averages the light that this frame's paths have found for each cell of the radiance cache with what it held before,
// and drops cells that no path has met for a while.
import common.frame;
import lighting.radiance_cache.radiance_cache;

// How many frames a cell averages over.
static const uint HISTORY_FRAMES = 32;
// With Feature.RadianceStyleReuse.
static const uint RADIANCE_STYLE_HISTORY_FRAMES = 64;
// Frames without a path.
static const uint EVICTION_AGE = 100;
// RadianceCache.CELLS_PER_ROW. Consecutive threads in a group read consecutive cells.
static const uint CELLS_PER_ROW = 1024;
static const uint GROUP_SIDE = 8;

[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 group : SV_GroupID, uint index : SV_GroupIndex)
{
    uint cell = (group.y * CELLS_PER_ROW + group.x * GROUP_SIDE) * GROUP_SIDE + index;
    resolveCell(cell, frame.has(Feature::RadianceStyleReuse) ? RADIANCE_STYLE_HISTORY_FRAMES : HISTORY_FRAMES,
        EVICTION_AGE);
}
