// Turns what light_change_pass.slang has found into how much of the past NVIDIA's denoiser may keep: all of it where
// the light of emissive blocks is as it was, and less the more of the light has changed. Without that, a lamp that is
// broken, placed or carried along fades or trails for as long as the denoiser remembers. Traces nothing.
import common.frame;
import lighting.emissive.light_sample;

[[vk::binding(0, 1)]] Texture2D<float4> motionVectorImage;
[[vk::binding(1, 1)]] Texture2D<float2> lightChangeImage;
[[vk::binding(2, 1)]] Texture2D<float> prevConfidenceImage;
[[vk::binding(3, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> confidenceOutput;

// Squares of light_change_pass.slang that a texel covers in each direction: the divisors of both targets.
static const uint CELL_SQUARES = 4;
// How many of them a texel looks at to each side. Each holds one pixel's pick, which says little by itself.
static const int REACH_SQUARES = 8;
// Light that is too dark for a change of it to show, while its noise would count as one.
static const float DARKNESS = 0.002;
// How fast the past goes with the share of light that has changed: a tenth of it leaves less than half.
static const float SENSITIVITY = 8;
// A lamp can disappear in a frame. Its indirect light takes a few more to leave the radiance cache.
// Recover slowly after a large change so the denoiser does not keep those last bounces.
static const float RECOVERY_SHARE = 0.25;
// Above half the gap, an R8 value can return to full confidence even from one step below it.
static const float SETTLED_SHARE = 0.6;
// Averaged to this power, a low value outlasts a high one.
static const float BLEND_POWER = 0.25;

float changedShare(uint2 cell, uint2 squares)
{
    // Wide and soft: where the changes of many pixels add up to little, there was none worth forgetting for.
    int2 middle = int2(cell * CELL_SQUARES + CELL_SQUARES / 2);
    float2 sum = 0;
    float weightSum = 0;
    for (int y = -REACH_SQUARES; y < REACH_SQUARES; y++)
    {
        for (int x = -REACH_SQUARES; x < REACH_SQUARES; x++)
        {
            int2 square = middle + int2(x, y);
            if (any(square < 0) || any(square >= int2(squares)))
                continue;

            float2 fromMiddle = abs(float2(x, y) + 0.5) / REACH_SQUARES;
            float weight = (1 - fromMiddle.x) * (1 - fromMiddle.y);
            sum += lightChangeImage[square] * weight;
            weightSum += weight;
        }
    }
    return saturate(sum.x / (sum.y + DARKNESS * weightSum));
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 cell : SV_DispatchThreadID)
{
    uint2 squares;
    lightChangeImage.GetDimensions(squares.x, squares.y);
    uint2 cells = (squares + CELL_SQUARES - 1) / CELL_SQUARES;
    if (any(cell >= cells))
        return;

    float confidence = pow(1 - changedShare(cell, squares), SENSITIVITY);

    uint cellPixels = CELL_SQUARES * SAMPLE_SPACING;
    uint2 pixel = min(cell * cellPixels + cellPixels / 2, frame.size - 1);
    float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
    if (frame.has(Kept::LightConfidence) && all(prevUv >= 0) && all(prevUv < 1))
    {
        float before = prevConfidenceImage[min(uint2(prevUv * cells), cells - 1)];
        if (confidence > before)
        {
            float share = lerp(RECOVERY_SHARE, SETTLED_SHARE, before);
            confidence = pow(lerp(pow(before, BLEND_POWER), pow(confidence, BLEND_POWER), share), 1 / BLEND_POWER);
        }
    }
    confidenceOutput[cell] = confidence;
}
