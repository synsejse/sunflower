// How linear light turns into what the display shows, with Complementary Shaders' color grading. The display pass and
// the hands share the same grading, with the hands limited to paper white.
module grading;
import common.color;
import common.noise;

// From 0 up to here, bright colors turn white.
static const float WHITE_LUMA = 16;
// In HDR only intense light sources approach neutral display peak.
static const float HDR_WHITE_LUMA = 200;
// From here down to 0, dark colors turn gray.
static const float GRAY_LUMA = 0.1;
static const float DARK_DESATURATION = 0.25;
// Complementary Shaders adds this to whatever saturation the player sets.
static const float EXTRA_SATURATION = 0.07;

// `color` is exposed already. `saturation` is the player's setting.
public float3 graded(float3 color, float saturation, float headroom = 0)
{
    float brightness = luma(color);
    float white = headroom > 1 ? linearToSrgb(float3(headroom)).x : 1;
    float whiteLuma = headroom > 1 ? HDR_WHITE_LUMA : WHITE_LUMA;
    float3 shown = lerp(tonemap(color, headroom), white, smoothstep(0, whiteLuma, brightness));
    float darkness = 1 - smoothstep(0, GRAY_LUMA, brightness);
    shown = lerp(shown, luma(shown), darkness * DARK_DESATURATION);

    saturation += EXTRA_SATURATION;
    float gray = saturation < 1 ? luma(shown) : (shown.r + shown.g + shown.b) / 3;
    return clamp(lerp(gray, shown, saturation), 0, white);
}

// Colors as by a white balance for bluer light if `warmth` is above 0, or for redder light if it is below. Gray keeps
// its brightness.
public float3 withWarmth(float3 light, float warmth)
{
    static const float3 WARMEST = float3(1.35, 1, 0.55);

    float3 tint = pow(WARMEST, warmth);
    return light * tint / luma(tint);
}

// Spreads brightness around middle gray. Hue and saturation stay the same.
public float3 withContrast(float3 light, float contrast)
{
    static const float MIDDLE_GRAY = 0.18;

    float brightness = luma(light);
    return brightness > 0 ? light * pow(brightness / MIDDLE_GRAY, contrast - 1) : 0;
}

// Darkens the corners of the display. `fromCenter` is 0 in its middle and 0.5 at its edges.
public float3 vignetted(float3 color, float2 fromCenter)
{
    // Bright colors stay as they are.
    return color * (1 - dot(fromCenter, fromCenter) * (1 - saturate(luma(color))));
}

// The gradients of sky and fog are finer than 8 bits can show. Noise of up to one step either way hides the edges
// between steps.
public float dither(uint2 pixel, uint frameIndex)
{
    float2 noise = spatiotemporalNoise(pixel, frameIndex);
    return (noise.x + noise.y - 1) / 255;
}
