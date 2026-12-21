// Fog, clouds and glass use gamma-encoded blending adapted from Complementary Shaders.
// Linear blending would make these layers too bright.
module air_layer;

public struct AirLayer
{
    // What it adds itself.
    public float3 light;
    // The share of what is behind that comes through.
    public float3 transmittance;

    // Clear air.
    public __init()
    {
        light = 0;
        transmittance = 1;
    }

    public __init(float3 light, float3 transmittance)
    {
        this.light = light;
        this.transmittance = transmittance;
    }

    // What is seen of `behind` through it.
    public float3 over(float3 behind)
    {
        return behind * transmittance + light;
    }

    // Puts something in front of it.
    [mutating]
    public void cover(float3 color, float opacity)
    {
        light = lerp(light, color, opacity);
        transmittance *= 1 - opacity;
    }

    // Puts something behind it.
    [mutating]
    public void append(float3 color, float opacity)
    {
        light += transmittance * opacity * color;
        transmittance *= 1 - opacity;
    }
};
