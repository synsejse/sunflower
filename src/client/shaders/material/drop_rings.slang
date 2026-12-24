// The rings that Complementary Shaders draws around the drops of rain that fall into puddles, and here into all water.
module drop_rings;
import common.frame;
import common.noise_texture;

// Each drop has a square of its own to fall into, in two layers.
static const float DROPS_PER_BLOCK = 2;
static const uint DROP_LAYERS = 2;
static const int DROPS_PER_HOUR = 5040;
static const float RING_RADIUS = 0.3;
static const float RING_WIDTH = 0.05;
static const float RING_HEIGHT = 0.12;
// Farther away rings would only flicker.
static const float RING_DISTANCE = 24;
static const float NOISE_TEXELS = 128;

// Slope of the water around the drops, along x and z of the world. `distance` is that from the camera.
public float2 dropRings(float2 position, float distance)
{
    float nearness = saturate(1 - distance / RING_DISTANCE);
    if (nearness <= 0)
        return 0;

    float2 slope = 0;
    for (uint layer = 0; layer < DROP_LAYERS; layer++)
    {
        float2 scaled = position * DROPS_PER_BLOCK + layer * 0.5;
        float2 square = floor(scaled);
        float2 noiseTexel = square + 0.5 + layer * float2(53, 91);
        float age = frame.repetitions(DROPS_PER_HOUR) + sampleNoise(noiseTexel / NOISE_TEXELS).r;
        // Every drop falls somewhere else, but never so close to the edge that its ring would be cut off.
        float2 offset = sampleNoise((noiseTexel + floor(age) % DROPS_PER_HOUR * float2(37, 17)) / NOISE_TEXELS).rb;
        float2 fromDrop = scaled - square - lerp(RING_RADIUS, 1 - RING_RADIUS, offset);

        float radius = length(fromDrop);
        float ring = (radius - frac(age) * RING_RADIUS) / RING_WIDTH;
        slope += fromDrop / max(radius, 1e-3) * ring * exp(-ring * ring) * (1 - frac(age));
    }
    return slope * RING_HEIGHT * nearness * frame.rainFactor;
}
