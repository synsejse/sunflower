// Tells NVIDIA's denoiser where to keep the past of a pixel although another surface is in it now. Blades of grass are
// narrower than a pixel, so the jitter of an upscaler or of TAA shows one blade, the next one and the ground behind
// them in turns. The denoiser would start over each time, and the pixel would sparkle in the colors of single rays.
// Traces nothing.
import common.frame;
import foliage.foliage;
import geometry.vertex_light_word;

[[vk::binding(0, 1)]] Texture2D<float4> motionVectorImage;
[[vk::binding(1, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> toleranceOutput;

// Pixels that a surface may move in a frame. Up to the first, the past is that of what the jitter shows in turns. From
// the second on it is that of something else, whose light would trail behind the blades.
static const float STEADY_MOTION = 0.25;
static const float MAX_MOTION = 0.5;

// Counts the pixels around it too, as the ground sparkles just as much where it shows between blades.
bool isAtFoliage(uint2 pixel)
{
    for (int y = -1; y <= 1; y++)
    {
        for (int x = -1; x <= 1; x++)
        {
            int2 neighbour = clamp(int2(pixel) + int2(x, y), 0, int2(frame.size) - 1);
            if (decodeFoliage(motionVectorImage[neighbour].w) != Foliage::None)
                return true;
        }
    }
    return false;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float motion = length(motionVectorImage[pixel].xy * frame.size);
    toleranceOutput[pixel] = isAtFoliage(pixel) ? 1 - smoothstep(STEADY_MOTION, MAX_MOTION, motion) : 0;
}
