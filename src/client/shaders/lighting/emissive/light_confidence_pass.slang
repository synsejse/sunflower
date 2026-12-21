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
// What this frame counts for against the frames before. A change shows in one frame only, but the reservoirs need a
// few to settle after it, and what they find meanwhile shouldn't stay.
static const float NEW_SHARE = 0.6;
// Averaged to this power, a low value outlasts a high one.
static const float BLEND_POWER = 0.25;

// The 8 cells across a group share 44 squares. The tent is separable, including the weight lost off screen.
static const int GROUP_SIDE = 8;
static const int TILE_SIDE = (GROUP_SIDE - 1) * CELL_SQUARES + 2 * REACH_SQUARES;
// Keep the input's RG16F precision so both arrays fit in 16 KiB.
groupshared uint changes[TILE_SIDE][TILE_SIDE];
groupshared float3 rows[TILE_SIDE][GROUP_SIDE];

float tent(int tap)
{
    return 1 - abs(tap + 0.5 - REACH_SQUARES) / REACH_SQUARES;
}

[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 cell : SV_DispatchThreadID, uint2 local : SV_GroupThreadID, uint index : SV_GroupIndex)
{
    uint2 squares;
    lightChangeImage.GetDimensions(squares.x, squares.y);
    int2 corner = int2((cell - local) * CELL_SQUARES + CELL_SQUARES / 2) - REACH_SQUARES;
    for (int i = index; i < TILE_SIDE * TILE_SIDE; i += GROUP_SIDE * GROUP_SIDE)
    {
        int2 offset = int2(i % TILE_SIDE, i / TILE_SIDE);
        int2 square = corner + offset;
        float2 change = 0;
        if (all(uint2(square) < squares))
            change = lightChangeImage[square];
        changes[offset.y][offset.x] = f32tof16(change.x) | (f32tof16(change.y) << 16);
    }
    GroupMemoryBarrierWithGroupSync();

    for (int y = local.y; y < TILE_SIDE; y += GROUP_SIDE)
    {
        float3 sum = 0;
        for (int tap = 0; tap < 2 * REACH_SQUARES; tap++)
        {
            int x = local.x * CELL_SQUARES + tap;
            bool inside = all(uint2(corner + int2(x, y)) < squares);
            uint packed = changes[y][x];
            sum += float3(f16tof32(packed), f16tof32(packed >> 16), inside ? 1 : 0) * tent(tap);
        }
        rows[y][local.x] = sum;
    }
    GroupMemoryBarrierWithGroupSync();

    uint2 cells = (squares + CELL_SQUARES - 1) / CELL_SQUARES;
    if (any(cell >= cells))
        return;

    float3 sum = 0;
    for (int tap = 0; tap < 2 * REACH_SQUARES; tap++)
        sum += rows[local.y * CELL_SQUARES + tap][local.x] * tent(tap);
    float changed = saturate(sum.x / (sum.y + DARKNESS * sum.z));
    float confidence = pow(1 - changed, SENSITIVITY);

    uint cellPixels = CELL_SQUARES * SAMPLE_SPACING;
    uint2 pixel = min(cell * cellPixels + cellPixels / 2, frame.size - 1);
    float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
    if (frame.has(Kept::LightConfidence) && all(prevUv >= 0) && all(prevUv < 1))
    {
        float before = prevConfidenceImage[min(uint2(prevUv * cells), cells - 1)];
        confidence = pow(lerp(pow(before, BLEND_POWER), pow(confidence, BLEND_POWER), NEW_SHARE), 1 / BLEND_POWER);
    }
    confidenceOutput[cell] = confidence;
}
