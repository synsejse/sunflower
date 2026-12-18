// How linear light turns into what the display shows, with Complementary Shaders' color grading. post_grade_pass.slang
// and post_final_pass.slang do it for the picture, hand_pass.slang for the player's hands.
module grading;
import common.color;
import common.frame;
import common.noise;

// From 0 up to here, bright colors turn white.
static const float WHITE_LUMA = 16;
// From here down to 0, dark colors turn gray.
static const float GRAY_LUMA = 0.1;
static const float DARK_DESATURATION = 0.25;
// Complementary Shaders adds this to whatever saturation the player sets.
static const float EXTRA_SATURATION = 0.07;

// `color` is exposed already, and `saturation` is the player's setting.
public float3 graded(float3 color, float saturation)
{
    float brightness = luma(color);
    float3 shown = lerp(tonemap(color), 1, smoothstep(0, WHITE_LUMA, brightness));
    float darkness = 1 - smoothstep(0, GRAY_LUMA, brightness);
    shown = lerp(shown, luma(shown), darkness * DARK_DESATURATION);

    saturation += EXTRA_SATURATION;
    float gray = saturation < 1 ? luma(shown) : (shown.r + shown.g + shown.b) / 3;
    return saturate(lerp(gray, shown, saturation));
}

// Darkens the corners of the display. `fromCenter` is 0 in its middle and 0.5 at its edges.
public float3 vignetted(float3 color, float2 fromCenter)
{
    // Bright colors stay as they are.
    return color * (1 - dot(fromCenter, fromCenter) * (1 - luma(color)));
}

// The gradients of sky and fog are finer than 8 bits can show. Noise of up to one step either way hides the edges
// between steps.
public float dither(uint2 pixel)
{
    float2 noise = spatiotemporalNoise(pixel, frame.frameIndex);
    return (noise.x + noise.y - 1) / 255;
}
