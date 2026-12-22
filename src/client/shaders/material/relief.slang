// Surfaces that stand out from their block, as if bright texels lay higher than dark ones.
module relief;
import common.frame;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import material.ipbr.ipbr;

// How wide the slope between two texels of different brightness is, and how steep it gets.
static const float RELIEF_SLOPE_TEXELS = 0.25;
static const float RELIEF_HEIGHT = 1.5;

// How far a block's surface stands out at a UV, judged by how bright its texture is there.
public float heightAt(Surface surface, IpbrMaterial material, float2 uv, float3 direction, RayFootprint footprint)
{
    return length(sampleFiltered(textures[NonUniformResourceIndex(material.textureIndex)], surface.mapping, uv,
        direction, material.distance, footprint).rgb);
}

// Turns the normal of a block as if the bright texels of its texture stood out from the dark ones.
public void addRelief(Surface surface, IpbrMaterial material, float3 direction, RayFootprint footprint,
                      inout float3 normal)
{
    // A plant takes light from above, whatever its quad looks like.
    if (!frame.has(Feature::TextureRelief) || !material.isBlock() || surface.foliage == Foliage::Plant)
        return;

    uint width, height, levels;
    textures[NonUniformResourceIndex(material.textureIndex)].GetDimensions(0, width, height, levels);
    float2 right = surface.mapping.uvStep(direction, footprint.right) * material.distance;
    float2 up = surface.mapping.uvStep(direction, footprint.up) * material.distance;
    // From the edge of what the footprint covers to the other one, or across the slope between two texels.
    float2 slopeWidth = RELIEF_SLOPE_TEXELS / float2(width, height);
    float2 span = max(sqrt(right * right + up * up), slopeWidth);
    float2 rise;
    rise.x = heightAt(surface, material, surface.uv + float2(span.x * 0.5, 0), direction, footprint)
        - heightAt(surface, material, surface.uv - float2(span.x * 0.5, 0), direction, footprint);
    rise.y = heightAt(surface, material, surface.uv + float2(0, span.y * 0.5), direction, footprint)
        - heightAt(surface, material, surface.uv - float2(0, span.y * 0.5), direction, footprint);

    float2 slope = clamp(rise * RELIEF_HEIGHT * slopeWidth / span, -1, 1);
    float3 uAxis = surface.mapping.uGrowth / max(length(surface.mapping.uGrowth), 1e-6);
    float3 vAxis = surface.mapping.vGrowth / max(length(surface.mapping.vGrowth), 1e-6);
    normal = normalize(normal - uAxis * slope.x - vAxis * slope.y);
}
