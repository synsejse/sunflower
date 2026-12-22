// What lit one pixel of every few, kept for a frame. light_change_pass.slang lights the same place with it once more,
// to see whether the light there has changed.
module light_sample;
import common.color;
import common.frame;
import common.noise;
import lighting.emissive.light_grid;

// Pixels in each direction that share one. The divisor of FrameTargets.Target.LIGHT_SAMPLE.
public static const uint SAMPLE_SPACING = 3;
static const uint RANDOM_STREAM = 11;

public struct LightSample
{
    // Which emitter, see emitterOf in light_grid.slang, and the noise for Emitter.samplePoint.
    public uint key;
    public float2 point;
    // Everything that the emitter's light was scaled by. 0 if the pixel had picked none.
    public float weight;
    // `arrivingLight` at the time, 0 if the emitter was hidden.
    public float light;

    public uint4 pack()
    {
        return uint4(key, packUnorm2x16(point), asuint(weight), asuint(light));
    }

    public static LightSample unpack(uint4 packed)
    {
        return { packed.x, unpackUnorm2x16ToFloat(packed.y), asfloat(packed.z), asfloat(packed.w) };
    }

    public static LightSample none()
    {
        return { 0, 0, 0, 0 };
    }
};

// The pixel of a square whose pick is kept in a frame. Another one every frame, so that each gets its turn.
public uint2 sampledPixel(uint2 square, uint frameIndex)
{
    Random random = Random(square, frameIndex, RANDOM_STREAM);
    uint2 pixel = square * SAMPLE_SPACING + min(uint2(random.next2() * SAMPLE_SPACING), SAMPLE_SPACING - 1);
    return min(pixel, frame.size - 1);
}

// How bright the light of an emitter's point is where it arrives, whichever way the surface faces. Leaving that out
// keeps two frames comparable: the camera rays of each meet other texels, and so other normals.
public float arrivingLight(Emitter emitter, float3 position, float3 point, float3 tint, float weight)
{
    return luminance(emitter.radianceAt(position, point) * tint) * weight;
}
