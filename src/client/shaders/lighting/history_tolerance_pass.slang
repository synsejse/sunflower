// Tells NVIDIA's denoiser where to keep the past of a pixel although another surface is in it now. At an edge, the
// jitter of an upscaler or of TAA shows the surface in front and the one behind it in turns. The denoiser would start
// over each time, and the pixel would flicker in the colors of single rays. Distant grass is nothing but edges.
// Traces nothing.
import common.frame;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
[[vk::binding(1, 1)]] Texture2D<float4> motionVectorImage;
[[vk::binding(2, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> toleranceOutput;

// How far the closeness of a surface may be from the average of two opposite neighbours, as a share of itself. That is
// 0 on any flat surface, also on ground that runs away from the camera, as closeness (1 / depth) is linear on screen.
static const float MAX_BEND = 0.01;

// Pixels that a surface may move in a frame. Up to the first, the past is that of what the jitter shows in turns. From
// the second on it is that of something else, whose light would trail behind.
static const float STEADY_MOTION = 0.25;
static const float MAX_MOTION = 0.5;

static const int2 AXES[4] = { int2(1, 0), int2(0, 1), int2(1, 1), int2(1, -1) };

float motionAt(uint2 pixel)
{
    return length(motionVectorImage[pixel].xy * frame.size);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float closeness = 1 / viewZImage[pixel];
    float bend = 0;
    // The neighbours count too, or the light of a mob would stay behind along its outline.
    float motion = motionAt(pixel);

    for (uint i = 0; i < 4; i++)
    {
        uint2 ahead = clamp(int2(pixel) + AXES[i], 0, int2(frame.size) - 1);
        uint2 behind = clamp(int2(pixel) - AXES[i], 0, int2(frame.size) - 1);

        float average = (1 / viewZImage[ahead] + 1 / viewZImage[behind]) / 2;
        bend = max(bend, abs(average / closeness - 1));
        motion = max(motion, max(motionAt(ahead), motionAt(behind)));
    }

    toleranceOutput[pixel] = bend > MAX_BEND ? 1 - smoothstep(STEADY_MOTION, MAX_MOTION, motion) : 0;
}
