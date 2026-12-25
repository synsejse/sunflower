// What mirrors in the End show besides Sunflower's own sky: the one that mods draw, and the beams. Both come from
// images of all that lies around the camera, on the six sides of a cube: those along x, y and z in one row, the
// opposite ones in the other.
module end_mirrors;
import common.frame;

static const uint2 CUBE_SIDES = uint2(3, 2);
// ModSky.CUBE_SIDE_PIXELS.
static const uint MOD_SKY_SIDE_PIXELS = 256;
// SceneBindings.BEAMS_SIDE_PIXELS.
public static const uint BEAMS_SIDE_PIXELS = 128;

// Gamma-encoded, see ModSky.java. Only valid with Kept.ModSky.
[[vk::binding(12, 0)]] Sampler2D<float4> modSkyImage;
// Linear, see end_beams_pass.slang. Only valid with Feature.VolumetricLight.
[[vk::binding(13, 0)]] Sampler2D<float3> beamsImage;

// Where a direction is in such an image. ModSky.worldToSide puts everything in the same place.
float2 cubeUv(float3 direction, uint sidePixels)
{
    float3 size = abs(direction);
    uint axis = size.x >= max(size.y, size.z) ? 0 : size.y >= size.z ? 1 : 2;
    float2 side = float2(-direction[(axis + 1) % 3] / direction[axis], direction[(axis + 2) % 3] / size[axis]);
    // The next side in the image isn't the one next to it on the cube.
    float2 uv = clamp(side * 0.5 + 0.5, 0.5 / sidePixels, 1 - 0.5 / sidePixels);
    return (float2(axis, direction[axis] < 0 ? 1 : 0) + uv) / CUBE_SIDES;
}

// The direction to the middle of a texel, whose place cubeUv finds.
public float3 cubeDirection(uint2 texel, uint sidePixels)
{
    uint2 side = texel / sidePixels;
    float2 place = (texel % sidePixels + 0.5) / sidePixels * 2 - 1;
    float towards = side.y == 0 ? 1 : -1;
    float3 direction;
    direction[side.x] = towards;
    direction[(side.x + 1) % 3] = -place.x * towards;
    direction[(side.x + 2) % 3] = place.y;
    return normalize(direction);
}

public float3 modSkyAroundCamera(float3 direction)
{
    return modSkyImage.SampleLevel(cubeUv(direction, MOD_SKY_SIDE_PIXELS), 0).rgb;
}

public float3 beamsAroundCamera(float3 direction)
{
    return beamsImage.SampleLevel(cubeUv(direction, BEAMS_SIDE_PIXELS), 0);
}
