module color;

public float luminance(float3 color)
{
    return dot(color, float3(0.2126, 0.7152, 0.0722));
}

public float3 srgbToLinear(float3 color)
{
    return select(color <= 0.04045, color / 12.92, pow((color + 0.055) / 1.055, 2.4));
}

public float3 linearToSrgb(float3 color)
{
    return select(color <= 0.0031308, color * 12.92, 1.055 * pow(color, 1 / 2.4) - 0.055);
}

// Narkowicz's fit of the ACES filmic curve.
public float3 filmic(float3 color)
{
    return saturate(color * (2.51 * color + 0.03) / (color * (2.43 * color + 0.59) + 0.14));
}
