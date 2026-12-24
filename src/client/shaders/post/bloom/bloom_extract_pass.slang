// Halves the scene into the largest level of the bloom.
import common.color;
import common.frame;
import post.bloom.bloom_fog;
import post.post_scene;
import post.post_settings;

[[vk::binding(5, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> levelOutput;

// A single pixel brighter than this, which is white on screen anyway, is noise: lights cover several.
static const float MAX_LONE_LUMA = 16;

float fogGain(SceneDistances distances)
{
    return lerp(bloomFogGain(distances.layer, post.bloomStrength),
        bloomFogGain(distances.surface, post.bloomStrength), distances.surfaceShare);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= max(frame.pictureSize / 2, 1)))
        return;

    float3 colors[4];
    float4 lumas;
    for (uint i = 0; i < 4; i++)
    {
        uint2 source = min(pixel * 2 + uint2(i & 1, i >> 1), frame.pictureSize - 1);
        colors[i] = sceneColor(source);
        lumas[i] = luma(colors[i]);
    }

    float3 sum = 0;
    for (uint i = 0; i < 4; i++)
    {
        uint2 source = min(pixel * 2 + uint2(i & 1, i >> 1), frame.pictureSize - 1);
        float brightestOther = max(lumas[(i + 1) & 3], max(lumas[(i + 2) & 3], lumas[(i + 3) & 3]));
        float limit = max(MAX_LONE_LUMA, brightestOther);
        float gain = post.bloomFog != 0 ? fogGain(sceneDistances(source)) : 1;
        sum += colors[i] * min(limit / max(lumas[i], 1e-4), 1) * gain;
    }
    levelOutput[pixel] = storableLight(sum / 4);
}
