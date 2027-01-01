// The long exposure of the photo mode: averages the scene's linear light over all frames since the picture has last
// changed, see LongExposure. Each sends its camera rays through other points of the pixels, and through another point
// of the lens.
import common.color;
import common.frame;

// As large as the frame is traced, or as the window if it replaces the average.
[[vk::binding(0, 1)]] Texture2D<float4> sceneImage;
// Linear light, and the weight of all frames in it. As large as the window, or larger for the photo alone.
[[vk::binding(1, 1)]] [[vk::image_format("rgba32f")]] RWTexture2D<float4> average;

// Mirrored in ExposureShare.java, 12 bytes.
struct ExposureShare
{
    // Whether the average starts over with this frame.
    uint replaces;
    float weight;
    // How much the frames before may count at most.
    float maxKeptWeight;
};
[[vk::push_constant]] ConstantBuffer<ExposureShare> share;

// Of the bell curve that weighs a frame's sample by the square of its distance in pixels, as in taa_pass.slang.
static const float SAMPLE_FALLOFF = 2.0;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    average.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    if (share.replaces != 0)
    {
        uint2 sceneSize;
        sceneImage.GetDimensions(sceneSize.x, sceneSize.y);
        average[pixel] = float4(sceneImage[pixel * sceneSize / size].rgb, share.weight);
        return;
    }

    // The traced pixel whose ray went closest to the middle of this one. A larger picture has several for each, which
    // take turns.
    float2 middle = (pixel + 0.5) * frame.size / size;
    float2 rayInPixel = 0.5 + frame.jitter * frame.size;
    int2 nearest = clamp(int2(round(middle - rayInPixel)), 0, int2(frame.size) - 1);
    float2 offset = (nearest + rayInPixel - middle) * size / frame.size;
    float weight = share.weight * exp(-SAMPLE_FALLOFF * dot(offset, offset));

    float4 before = average[pixel];
    float total = min(before.a, share.maxKeptWeight) + weight;
    average[pixel] = float4(lerp(before.rgb, storableLight(sceneImage[nearest].rgb), weight / total), total);
}
