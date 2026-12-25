// The End's beams all around the camera, as mirrors show them before the sky. volumetric_pass.slang has those that the
// camera sees itself. They shine from so far away that it doesn't matter where around the camera a mirror is. Nothing
// is known of the islands that would shade them.
import air.dimension_volumes;
import common.frame;
import common.math;
import sky.end_mirrors;

[[vk::binding(0, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> beamsOutput;

static const uint STEPS = 24;

// Up to where the air of the End scatters this share of the light along a ray, the inverse of END_AIR.upTo.
float distanceWith(float share)
{
    float x = 0.5 - sin(asin(1 - 2 * share) / 3);
    return END_AIR.range * pow(x, 1 / END_AIR.curve);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    float3 direction = cubeDirection(texel, BEAMS_SIDE_PIXELS);
    float3 light = 0;
    for (uint i = 0; i < STEPS; i++)
        light += endBeams(direction, distanceWith((i + 0.5) / STEPS));
    beamsOutput[texel] = max(light * (frame.volumetricIntensity / STEPS), 0);
}
