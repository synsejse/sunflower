// The sky that mods draw in the End, all around the camera. ModSky.java draws it.
module mod_sky;
import common.frame;

static const float2 CUBE_SIDES = float2(3, 2);
// ModSky.CUBE_SIDE_PIXELS.
static const float SIDE_PIXELS = 256;

// The sides of a cube around the camera: those along x, y and z in one row, the opposite ones in the other.
// Gamma-encoded.
[[vk::binding(12, 0)]] Sampler2D<float4> modSkyImage;

// Only valid with Kept.ModSky. ModSky.worldToSide puts everything in the same place.
public float3 modSkyAroundCamera(float3 direction)
{
    float3 size = abs(direction);
    uint axis = size.x >= max(size.y, size.z) ? 0 : size.y >= size.z ? 1 : 2;
    float2 side = float2(-direction[(axis + 1) % 3] / direction[axis], direction[(axis + 2) % 3] / size[axis]);
    // The next side in the image isn't the one next to it on the cube.
    float2 uv = clamp(side * 0.5 + 0.5, 0.5 / SIDE_PIXELS, 1 - 0.5 / SIDE_PIXELS);
    return modSkyImage.SampleLevel((float2(axis, direction[axis] < 0 ? 1 : 0) + uv) / CUBE_SIDES, 0).rgb;
}
