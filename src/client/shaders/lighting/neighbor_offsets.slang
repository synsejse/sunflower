// Where RTXDI's spatial passes look for neighbours, for RTXDI_NEIGHBOR_OFFSETS_BUFFER.
module neighbor_offsets;
import common.noise;

// In a disc of radius 1. RTXDI reads them from a buffer of so many.
public static const uint NEIGHBOR_OFFSETS = 8192;

public struct NeighborOffsets
{
    public __subscript(uint index) -> float2
    {
        get
        {
            // The R2 low-discrepancy sequence.
            return concentricDisc(frac(0.5 + index * float2(0.7548776662, 0.5698402910)));
        }
    }
};
public static const NeighborOffsets neighborOffsets = {};
