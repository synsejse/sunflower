// Complementary Shaders' noise image. Its sky, smoke, storm and beams only look the same with the same noise.
module noise_texture;

// NoiseTexture fills it: white noise in red, soft clouds in green, blue noise in blue. It repeats after 1.
[[vk::binding(5, 0)]] Sampler2D<float4> noiseImage;

static const float LAYERS = 128;
// Of noise3D, and what it gives on average.
public static const float NOISE_FEATURE_WIDTH = 1 / LAYERS;
public static const float MEAN_NOISE = 0.5;
// How far each layer of noise3D is moved from the one below, in texels.
static const float2 LAYER_OFFSET = float2(23, 29) / LAYERS;

public float3 sampleNoise(float2 position)
{
    return noiseImage.SampleLevel(position, 0).rgb;
}

// Smooth noise in three dimensions: two layers of the image, mixed. Repeats after 1 too.
public float noise3D(float3 position)
{
    float height = frac(position.z) * LAYERS;
    float layer = floor(height);
    float below = sampleNoise(position.xy + LAYER_OFFSET * layer).r;
    float above = sampleNoise(position.xy + LAYER_OFFSET * (layer + 1)).r;
    return lerp(below, above, height - layer);
}
