// The waves that boats, swimmers and everything else make as they move through water. wake_step_pass.slang moves them
// on and wake_slope_pass.slang draws what this looks up: a square around the camera, for water of one height.
module wakes;
import common.frame;

// Mirrored in Wakes.java and WaterMap.java.
public static const uint WAKE_BLOCKS = 64;
public static const uint CELLS_PER_BLOCK = 8;
public static const uint WAKE_CELLS = WAKE_BLOCKS * CELLS_PER_BLOCK;

// In blocks. Water that flows away is a bit lower than still water, and the waves run on over it.
static const float SAME_SURFACE = 0.3;

public struct Wake
{
    // How much higher the water gets per block, along x and z.
    public float2 slope;
    // How much that changes per block, in both directions together. Less than 0 on top of a wave.
    public float bend;
    // How much air the waves have beaten into the water, from 0 to 1.
    public float foam;

    public static Wake none()
    {
        return { 0, 0, 0 };
    }
};

// SceneBindings binds it: the members of Wake.
[[vk::binding(11, 0)]] Sampler2D<float4> wakeImage;

// The waves at a position on the surface of water, relative to the camera like all of them.
public Wake wakeAt(float3 position)
{
    float3 offset = position - frame.wakeCenter;
    float2 place = offset.xz / WAKE_BLOCKS + 0.5;
    if (abs(offset.y) > SAME_SURFACE || any(place != saturate(place)))
        return Wake.none();

    float4 texel = wakeImage.SampleLevel(place, 0);
    return { texel.xy, texel.z, texel.w };
}
