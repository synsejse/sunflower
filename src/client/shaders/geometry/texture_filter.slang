// How wide rays are on what they hit, to filter textures by it. Rays have no screen derivatives, so ray differentials
// stand in for them (Igehy, "Tracing Ray Differentials").
module texture_filter;
import common.frame;
import common.noise;
import geometry.terrain;

// How far the rays beside a ray have moved from it at distance 1.
public struct RayFootprint
{
    public float3 right;
    public float3 up;

    // Of a ray that is `spread` wide at distance 1.
    public static RayFootprint cone(float3 direction, float spread)
    {
        float3x3 basis = basisAround(direction);
        return { mul(basis, float3(spread, 0, 0)), mul(basis, float3(0, spread, 0)) };
    }
};

// Of a camera ray, as wide as Frame.textureSpread.
public RayFootprint cameraFootprint(uint2 pixel)
{
    float3 direction = cameraRay(pixel);
    float2 share = float2(frame.size) / frame.pictureSize;
    return { (cameraRay(pixel + uint2(1, 0)) - direction) * share.x,
        (cameraRay(pixel + uint2(0, 1)) - direction) * share.y };
}

// Samples what a ray's footprint covers of a triangle's texture, like vanilla's terrain shader does: up close, texels
// stay squares whose edges are as wide as a pixel, and with the distance, they blur. `uv` is where the ray hits.
public float4 sampleFiltered(Sampler2D<float4> texture, TextureMapping mapping, float2 uv, float3 direction,
                             float distance, RayFootprint footprint)
{
    // No part of the footprint may leave the quad, as another texture of the atlas begins there.
    float2 right = clamp(mapping.uvStep(direction, footprint.right) * distance, -2 * mapping.uvExtent,
        2 * mapping.uvExtent);
    float2 up = clamp(mapping.uvStep(direction, footprint.up) * distance, -2 * mapping.uvExtent,
        2 * mapping.uvExtent);
    float2 reach = min(0.5 * sqrt(right * right + up * up), mapping.uvExtent);
    uv = clamp(uv, mapping.uvMiddle - mapping.uvExtent + reach, mapping.uvMiddle + mapping.uvExtent - reach);

    // The sampler blends all the way from the middle of one texel to the next. Only the pixel on their edge may.
    uint width, height, levels;
    texture.GetDimensions(0, width, height, levels);
    float2 size = float2(width, height);
    float2 texel = uv * size;
    float2 edge = round(texel);
    texel = edge + clamp((texel - edge) / clamp(2 * reach * size, 1e-3, 1), -0.5, 0.5);
    return texture.SampleGrad(texel / size, right, up);
}
