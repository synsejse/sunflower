// The light in the air before the camera, as air_light_pass.slang leaves it to volumetric_pass.slang and to itself for
// the next frame: columns of cells along the camera rays, each with the light at a place in the world. So what has been
// found stays right however the camera moves. Cells that nobody can see are empty, and none has light from behind what the
// camera sees.
module air_grid;
import common.frame;
import common.math;
import sky.atmosphere;

// Target.AIR_SUNLIGHT and Target.AIR_GLOW have the same.
public static const uint COLUMN_PIXELS = 8;
public static const uint SLICES = 64;
// Grid range in blocks, derived from the shadow map distance in Complementary Shaders.
public static const float GRID_RANGE = 188;
// Of the glow of lamps.
public static const float GLOW_RANGE = 128;

public uint2 gridColumns()
{
    return (frame.size + COLUMN_PIXELS - 1) / COLUMN_PIXELS;
}

// How far from the eye a slice begins, which may lie between two of them.
public float sliceStart(float slice)
{
    // A quadratic spacing makes the cells about as deep as they are wide up close.
    return pow2(slice / SLICES) * GRID_RANGE;
}

public float sliceAt(float distance)
{
    return sqrt(max(distance / GRID_RANGE, 0)) * SLICES;
}

// Where in the picture a place in the grid is, in columns from its corner.
public float2 columnUv(float2 column)
{
    return column * COLUMN_PIXELS / frame.size;
}

// Where to sample the grid for a place in the picture and a slice.
public float3 gridUv(float2 uv, float slice)
{
    return float3(uv * frame.size / (gridColumns() * COLUMN_PIXELS), clamp(slice, 0.5, SLICES - 0.5) / SLICES);
}

// Samples a volume whose empty cells are all 0, without letting them darken those next to them. `filled` is how much of
// the sample is not empty.
public float3 filledShare(float3 light, float filled)
{
    return light / max(filled, 1e-3);
}

// Of the Overworld's lightshafts, before anything that depends on the view.
public float3 shaftColor()
{
    return skyPalette.lightshaft * (1 + 0.6 * frame.inDry * frame.rainFactor);
}
