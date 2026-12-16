// Averages what volumetric_pass.slang has found over the last frames, moved along with the camera. Its few random rays
// per frame would otherwise show as grain, most of all in the glow of lamps that only shine through a window. Traces
// nothing.
//
// Light in the air has no surface that motion vectors could follow. The glow stays where its lamps are, so it moves like
// something at the distance that most of it comes from.
import common.color;
import common.frame;
import common.math;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
[[vk::binding(1, 1)]] Texture2D<float4> volumetricsImage;
[[vk::binding(2, 1)]] Texture2D<float4> lightFogImage;
[[vk::binding(3, 1)]] Texture2D<float4> prevVolumetricsImage;
[[vk::binding(4, 1)]] Texture2D<float4> prevLightFogImage;
[[vk::binding(5, 1)]] Texture2D<float2> prevRecordImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> volumetricsOutput;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> lightFogOutput;
// How far away the surface behind the air is, up to MAX_RANGE, and how many frames the average is made of.
[[vk::binding(8, 1)]] [[vk::image_format("rg16f")]] RWTexture2D<float2> recordOutput;

// About half a second, after which light that has gone out is forgotten.
static const float MAX_FRAMES = 32;
// The glow ends here, and nearly all of the rest is nearer too. Farther surfaces all have the same air before them.
static const float MAX_RANGE = 128;
// How much nearer or farther, relative to the distance, the end of the air may be to count as the same.
static const float RANGE_TOLERANCE = 0.1;
// Lightshafts and storms are all along the ray. Their distance only has to be about right.
static const float TYPICAL_DISTANCE = 24;
// Below this much of a bilinear sample, its neighbours have to help out.
static const float MIN_WEIGHT = 0.1;

struct History
{
    float4 value;
    // 0 if nothing has been found.
    float frames;
};

int2 lastTexel()
{
    return int2((frame.size + VOLUMETRIC_DIVISOR - 1) / VOLUMETRIC_DIVISOR) - 1;
}

// Where the air at a distance along a camera ray was last frame, in texels.
float2 previousPosition(uint2 pixel, float3 direction, float distance)
{
    float3 position = frame.eye + direction * distance;
    float2 motion = clipUv(mul(frame.prevWorldToClip, float4(position + frame.cameraDelta, 1)))
        - clipUv(mul(frame.worldToClip, float4(position, 1)));
    return (float2(pixel) + motion * frame.size) / VOLUMETRIC_DIVISOR;
}

void addSample(Texture2D<float4> image, int2 texel, float weight, float range, inout History sum, inout float weightSum)
{
    float2 record = prevRecordImage[clamp(texel, 0, lastTexel())];
    if (abs(record.x - range) > RANGE_TOLERANCE * range)
        return;

    sum.value += image[clamp(texel, 0, lastTexel())] * weight;
    sum.frames += record.y * weight;
    weightSum += weight;
}

// `range` is how far the same air reached last frame.
History loadHistory(Texture2D<float4> image, float2 position, float range)
{
    History sum = { 0, 0 };
    if (!frame.has(Kept::Volumetrics) || any(position < -0.5) || any(position > lastTexel() + 0.5))
        return sum;

    float weightSum = 0;
    int2 corner = int2(floor(position));
    float2 toNext = position - corner;
    for (uint i = 0; i < 4; i++)
    {
        int2 offset = int2(i & 1, i >> 1);
        float2 weights = select(offset == 1, toNext, 1 - toNext);
        addSample(image, corner + offset, weights.x * weights.y, range, sum, weightSum);
    }

    // At edges, the texel itself may have had the other surface behind it, as the jitter of camera rays goes to and fro.
    if (weightSum < MIN_WEIGHT)
    {
        sum = { 0, 0 };
        weightSum = 0;
        int2 nearest = int2(round(position));
        for (int y = -1; y <= 1; y++)
            for (int x = -1; x <= 1; x++)
                addSample(image, nearest + int2(x, y), 1, range, sum, weightSum);
    }
    if (weightSum <= 0)
        return { 0, 0 };
    return { sum.value / weightSum, sum.frames / weightSum };
}

// How far away most of the glow around a texel is, or 0 if there is none.
float glowDistance(int2 texel)
{
    float sum = 0;
    float weightSum = 0;
    for (int y = -1; y <= 1; y++)
    {
        for (int x = -1; x <= 1; x++)
        {
            float4 lightFog = lightFogImage[clamp(texel + int2(x, y), 0, lastTexel())];
            float weight = luminance(lightFog.rgb);
            sum += lightFog.a * weight;
            weightSum += weight;
        }
    }
    return weightSum > 0 ? sum / weightSum : 0;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    if (any(texel > uint2(lastTexel())))
        return;

    uint2 pixel = texel * VOLUMETRIC_DIVISOR;
    float3 direction = cameraRay(pixel);
    float distance = rayDistance(direction, viewZImage[pixel]);
    float range = min(distance, MAX_RANGE);
    float3 end = frame.eye + direction * range;
    float prevRange = distance < MAX_RANGE ? length(end + frame.cameraDelta - frame.prevEye) : MAX_RANGE;

    float lightDistance = glowDistance(int2(texel));
    float2 lightFogPosition = previousPosition(pixel, direction, lightDistance > 0 ? lightDistance : range);
    History lightFog = loadHistory(prevLightFogImage, lightFogPosition, min(prevRange, MAX_RANGE));
    float2 volumetricsPosition = previousPosition(pixel, direction, min(range, TYPICAL_DISTANCE));
    History volumetrics = loadHistory(prevVolumetricsImage, volumetricsPosition, min(prevRange, MAX_RANGE));

    float lightFogFrames = min(lightFog.frames + 1, MAX_FRAMES);
    float volumetricsFrames = min(volumetrics.frames + 1, MAX_FRAMES);
    lightFogOutput[texel] = roundToHalf(lerp(lightFog.value, lightFogImage[texel], 1 / lightFogFrames));
    volumetricsOutput[texel] = roundToHalf(lerp(volumetrics.value, volumetricsImage[texel], 1 / volumetricsFrames));
    recordOutput[texel] = float2(range, min(lightFogFrames, volumetricsFrames));
}
