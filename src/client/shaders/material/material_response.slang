// How surfaces with Complementary Shaders' Integrated PBR+ answer light: its own highlight and Fresnel curves, which
// have little to do with the physical ones in brdf.slang. They are mixed gamma-encoded.
module material_response;
import common.frame;
import common.math;
import material.celestial_highlight;

// How a surface reflects at different angles, and in which color.
public enum Fresnel : uint
{
    Plain,
    Intense,
    Copper,
    Gold,
    Redstone,
};

// The image has no room for more. Ice and metals have about half of it.
static const float MAX_HIGHLIGHT_STRENGTH = 8;
// Less smooth surfaces don't reflect enough to see it.
static const float MIN_SMOOTHNESS = 0.005;
// As far apart as Complementary Shaders' noise sets the reflection rays of the roughest surfaces.
static const float MAX_REFLECTION_ROUGHNESS = 0.35;

public struct MaterialResponse
{
    public float highlightSmoothness;
    public float smoothness;
    public Fresnel fresnel;
    public float highlightStrength;

    // For Target.MATERIAL.
    public float4 packed()
    {
        return float4(highlightSmoothness, smoothness, uint(fresnel) / 255.0,
            highlightStrength / MAX_HIGHLIGHT_STRENGTH);
    }

    public __init(float4 packed)
    {
        highlightSmoothness = packed.x;
        smoothness = packed.y;
        fresnel = Fresnel(uint(round(packed.z * 255)));
        highlightStrength = packed.w * MAX_HIGHLIGHT_STRENGTH;
    }

    public __init(float highlightSmoothness, float smoothness, Fresnel fresnel, float highlightStrength)
    {
        this.highlightSmoothness = highlightSmoothness;
        this.smoothness = smoothness;
        this.fresnel = fresnel;
        this.highlightStrength = highlightStrength;
    }

    // The share of what is seen on the surface that is a reflection.
    public float reflectance(float cosView)
    {
        float share = (1 - cosView) * 0.7 + 0.3;
        share = fresnel == Fresnel::Plain ? share * share : share * 0.75 + 0.25;
        return share * easeOut(smoothness, 2);
    }

    public float3 reflectionTint()
    {
        switch (fresnel)
        {
        case Fresnel::Copper:
            return lerp(float3(0.5, 0.75, 0.5), float3(1, 0.45, 0.3), easeOut(smoothness, 2));
        case Fresnel::Gold:
            return float3(1, 0.8, 0.5);
        case Fresnel::Redstone:
            return float3(1, 0.3, 0.2);
        default:
            return 1;
        }
    }

    // Highlight of the sun, the moon or the End's light, where nothing shades the surface.
    public float3 highlight(float3 normal, float3 geometricNormal, float3 view)
    {
        return celestialHighlight(normal, geometricNormal, view, highlightSmoothness) * highlightStrength;
    }
};

// The roughness for reflection rays, as everything else has it. 1 for surfaces without reflections, see isMatte.
public float reflectionRoughness(float smoothness)
{
    return smoothness < MIN_SMOOTHNESS ? 1 : MAX_REFLECTION_ROUGHNESS * (1 - smoothness);
}

// The roughness that a surface this smooth is lit with. Without materials, only puddles are smooth.
public float roughnessOf(float smoothness)
{
    return frame.has(Feature::IntegratedPbr)
        ? reflectionRoughness(smoothness)
        : frame.defaultRoughness * (1 - smoothness);
}

// Whether a surface with a roughness of reflectionRoughness reflects nothing.
public bool isMatte(float roughness)
{
    return frame.has(Feature::IntegratedPbr) && roughness > 0.99;
}
