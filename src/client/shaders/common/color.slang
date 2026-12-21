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

// Complementary Shaders mixes nearly all of its colors in this encoding, so what was ported from it does too.
public float3 gammaToLinear(float3 color)
{
    return pow(max(color, 0), 2.2);
}

public float3 linearToGamma(float3 color)
{
    return pow(max(color, 0), 1 / 2.2);
}

// What Complementary Shaders weighs colors with.
public float luma(float3 color)
{
    return dot(color, float3(0.299, 0.587, 0.114));
}

// A color that a half-float image can hold. A single NaN or infinity would spread over the screen with the bloom.
public float3 storableLight(float3 color)
{
    static const float MAX_HALF = 65504;
    return select(color > 0, min(color, MAX_HALF), 0);
}

// To the nearest value that a half can hold. Images cut off the rest of the bits instead, which adds up over many frames
// and darkens whatever is averaged over time.
public float4 roundToHalf(float4 value)
{
    const uint droppedBits = 13;
    return asfloat((asuint(value) + (1u << (droppedBits - 1))) & ~((1u << droppedBits) - 1));
}

// storableLight for the inputs of the denoiser. It squares them, and would keep a NaN in its history for good.
public float3 denoisableLight(float3 color)
{
    static const float MAX_SQUARABLE = 250;
    return select(color > 0, min(color, MAX_SQUARABLE), 0);
}

// Brightness and two differences of color, along which colors differ the least from each other. NRD's REBLUR keeps
// light in the same form.
public float3 toYCoCg(float3 color)
{
    float brightness = dot(color, float3(0.25, 0.5, 0.25));
    return float3(brightness, 0.5 * (color.r - color.b), dot(color, float3(-0.25, 0.5, -0.25)));
}

public float3 fromYCoCg(float3 color)
{
    float withoutGreen = color.x - color.z;
    return float3(withoutGreen + color.y, color.x + color.z, withoutGreen - color.y);
}

// Maps linear light to what the display shows, encoded for it: Lottes' curve with Complementary Shaders' settings, and
// its lift of the darkest colors.
public float3 tonemap(float3 color, float headroom = 0)
{
    static const float CONTRAST = 1.05;
    static const float MAX_INPUT = 8;
    static const float MIDDLE = 0.25;
    static const float DARK_LIFT_END = 0.1;
    static const float DARK_LIFT = 0.75;

    float maxPowered = pow(MAX_INPUT, CONTRAST);
    float middlePowered = pow(MIDDLE, CONTRAST);
    float range = (maxPowered - middlePowered) * MIDDLE;
    float slope = (maxPowered * MIDDLE - middlePowered) / range;
    float offset = maxPowered * middlePowered * (1 - MIDDLE) / range;

    color = max(color, 0);
    float3 powered = pow(color, CONTRAST);
    float3 mapped = powered / (powered * slope + offset);
    if (headroom > 1)
    {
        // Join a Reinhard shoulder to Lottes at middle gray with the same value and derivative.
        // This keeps shadows stable and avoids a separate brightness threshold for each channel at white.
        float gradient = CONTRAST * (1 - slope * MIDDLE);
        float3 above = max(color - MIDDLE, 0) * gradient;
        float range = headroom - MIDDLE;
        mapped = select(color > MIDDLE, MIDDLE + range * above / (range + above), mapped);
    }
    float3 shown = linearToSrgb(mapped);
    float lift = smoothstep(DARK_LIFT_END, 0, luma(color)) * DARK_LIFT;
    shown = lerp(shown, linearToGamma(color), lift);
    return headroom > 1 ? shown : saturate(shown);
}
