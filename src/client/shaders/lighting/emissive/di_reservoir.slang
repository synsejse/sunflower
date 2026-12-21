// What the ReSTIR passes remember of a pixel: one emitter that stands in for all of them. From "Spatiotemporal
// reservoir resampling for real-time ray tracing with dynamic direct lighting" by Bitterli et al., with the weights of
// "Generalized Resampled Importance Sampling" by Lin et al.
module di_reservoir;
import common.frame;
import common.noise;

// 20 bytes, FrameTargets.RESERVOIR_BYTES
public struct PackedReservoir
{
    public uint key;
    public uint point;
    public float weight;
    public float viewZ;
    // Octahedral normal in 2x 12 bits, confidence in the upper 8.
    public uint normalConfidence;
};

public struct Reservoir
{
    // Which emitter, see emitterOf in light_grid.slang.
    public uint key;
    // The noise for Emitter.samplePoint. Choosing the point this way for every surface keeps its probability the same.
    public float2 point;
    // Takes the place of one over the probability of having drawn this emitter. 0 if it, or every one, is hidden.
    public float weight;
    // How many frames' worth of candidates went into it.
    public float confidence;

    // The surface it was made for.
    public float3 normal;
    public float viewZ;

    public PackedReservoir pack()
    {
        return { key, packUnorm2x16(point), weight, viewZ, packNormal24(normal) | uint(round(confidence)) << 24 };
    }

    public static Reservoir unpack(PackedReservoir packed)
    {
        Reservoir reservoir;
        reservoir.key = packed.key;
        reservoir.point = unpackUnorm2x16ToFloat(packed.point);
        reservoir.weight = packed.weight;
        reservoir.confidence = packed.normalConfidence >> 24;
        reservoir.normal = unpackNormal24(packed.normalConfidence);
        reservoir.viewZ = packed.viewZ;
        return reservoir;
    }

    // For a pixel without a surface that could be lit.
    public static Reservoir none()
    {
        Reservoir reservoir = {};
        reservoir.normal = float3(0, 1, 0);
        reservoir.viewZ = SKY_VIEW_Z;
        return reservoir;
    }
};

// Picks one of several emitters at random, in proportion to their weights.
public struct Selection
{
    public uint key;
    public float2 point;
    // Of the one that is picked, for the surface in question.
    public float importance;
    float weightSum;

    // Spelled out because for other modules, `{}` leaves members undefined that aren't public.
    public __init()
    {
        key = 0;
        point = 0;
        importance = 0;
        weightSum = 0;
    }

    [mutating]
    public void add(inout Random random, uint newKey, float2 newPoint, float newImportance, float weight)
    {
        float sum = weightSum + weight;
        if (!isfinite(sum) || !isfinite(newImportance))
            return;

        weightSum = sum;
        if (random.next() * weightSum >= weight)
            return;

        key = newKey;
        point = newPoint;
        importance = newImportance;
    }

    // See Reservoir.weight.
    public float weight()
    {
        return importance > 0 ? weightSum / importance : 0;
    }
};
