// Anisotropic filtering for camera rays, which have no screen derivatives: ray differentials stand in for them.
//
// The taps along the footprint's long axis and how they are weighed follow Complementary Shaders'
// anisotropicFiltering.glsl, which is licensed under the Mozilla Public License 2.0, https://www.mozilla.org/MPL/2.0/.
module anisotropic;
import common.frame;
import geometry.terrain;

// What a ray covers on the surfaces that it hits.
public struct RayFootprint
{
    // Width of it at distance 1.
    public float spread;
    // At most this many taps along its long axis. 1 filters the same in all directions, which only needs `spread`.
    public uint maxAnisotropy;
    // The rays one pixel to the right and one up. They start where this ray does.
    public float3 rightDirection;
    public float3 upDirection;

    // For rays that don't belong to a pixel.
    public static RayFootprint cone(float spread)
    {
        return { spread, 1, 0, 0 };
    }

    // Like Complementary Shaders, only for opaque terrain.
    public bool isAnisotropicOn(GeometryRecord record)
    {
        return maxAnisotropy > 1 && !record.hasFlag(FLAG_DYNAMIC) && record.layer != LAYER_TRANSLUCENT;
    }
};

public RayFootprint cameraFootprint(uint2 pixel)
{
    return { frame.pixelSpread, frame.maxAnisotropy, cameraRay(pixel + uint2(1, 0)), cameraRay(pixel + uint2(0, 1)) };
}

// How a terrain triangle maps the atlas.
struct TextureMapping
{
    float3 areaNormal;
    // How much the barycentric weights of the second and the third corner grow along each axis.
    float3 gradientB;
    float3 gradientC;
    float2 uvAb;
    float2 uvAc;
    // What the whole quad shows of its sprite.
    float2 uvMin;
    float2 uvMax;

    // How far the UV moves from this ray's hit to that of a neighbour, whose direction is moved along this ray until
    // it ends on the triangle's plane. Unlike where the neighbour itself hits, that stays finite up to the horizon.
    float2 uvStep(float3 direction, float3 neighbour, float distance)
    {
        float slope = dot(areaNormal, neighbour) / dot(areaNormal, direction);
        float3 step = (neighbour - direction * slope) * distance;
        return uvAb * dot(gradientB, step) + uvAc * dot(gradientC, step);
    }
};

TextureMapping loadTextureMapping(GeometryRecord record, uint triangle)
{
    uint* words = bit_cast<uint*>(record.vertexBuffer);
    uint3 corners = vertexIndices(record, triangle);
    // The corner that only the quad's other triangle has. Without it, the two would be clamped differently where
    // flowing water and lava show a turned part of their sprite.
    uint lastCorner = record.firstVertex + triangle / 2 * 4 + ((triangle & 1) == 0 ? 3 : 1);
    Vertex a = loadVertex(words + corners.x * TERRAIN_VERTEX_WORDS);
    Vertex b = loadVertex(words + corners.y * TERRAIN_VERTEX_WORDS);
    Vertex c = loadVertex(words + corners.z * TERRAIN_VERTEX_WORDS);
    Vertex d = loadVertex(words + lastCorner * TERRAIN_VERTEX_WORDS);

    float3 ab = b.position - a.position;
    float3 ac = c.position - a.position;

    TextureMapping mapping;
    mapping.areaNormal = cross(ab, ac);
    float areaSquared = dot(mapping.areaNormal, mapping.areaNormal);
    mapping.gradientB = cross(ac, mapping.areaNormal) / areaSquared;
    mapping.gradientC = cross(mapping.areaNormal, ab) / areaSquared;
    mapping.uvAb = b.uv - a.uv;
    mapping.uvAc = c.uv - a.uv;
    mapping.uvMin = min(min(a.uv, b.uv), min(c.uv, d.uv));
    mapping.uvMax = max(max(a.uv, b.uv), max(c.uv, d.uv));
    return mapping;
}

// The ellipse that a pixel's circle becomes on the texture, in texels.
struct Ellipse
{
    float2 longAxis;
    float longLength;
    float shortLength;
};

Ellipse footprintEllipse(float2 right, float2 up)
{
    // Its axes are the eigenvectors of this symmetric matrix, and their lengths the roots of the eigenvalues.
    float xx = right.x * right.x + up.x * up.x;
    float xy = right.x * right.y + up.x * up.y;
    float yy = right.y * right.y + up.y * up.y;
    float middle = (xx + yy) * 0.5;
    float offset = length(float2((xx - yy) * 0.5, xy));
    float longSquared = middle + offset;

    // Two ways to write the same vector, of which one vanishes when the axis is that of x or y.
    float2 axis = xx >= yy ? float2(longSquared - yy, xy) : float2(xy, longSquared - xx);
    float axisLength = length(axis);

    Ellipse ellipse;
    ellipse.longLength = sqrt(longSquared);
    ellipse.shortLength = sqrt(max(middle - offset, 0));
    // A circle has no long axis, so any will do.
    ellipse.longAxis = axisLength > 0 ? axis / axisLength * ellipse.longLength : float2(ellipse.longLength, 0);
    return ellipse;
}

// Samples the block atlas at a terrain triangle, without the vertex colour. No tap leaves what the quad shows of its
// sprite, since the next one in the atlas begins there. An atlas without mip levels just ignores the level.
//
// Complementary Shaders takes 4 taps from the sharpest mip level and leaves the rest to TAA, whose average over many
// frames is what the matching level holds already.
public float4 sampleAnisotropic(Sampler2D<float4> atlas, GeometryRecord record, uint triangle, float2 uv,
                                float3 direction, float distance, RayFootprint footprint)
{
    static const float MIN_WEIGHT = 1e-4;
    // In texels of the sharpest level. Keeps rounding from reaching the next texel, which can be of another sprite.
    static const float EDGE_INSET = 1.0 / 16;

    uint width, height, levels;
    atlas.GetDimensions(0, width, height, levels);
    float2 size = float2(width, height);

    TextureMapping mapping = loadTextureMapping(record, triangle);
    Ellipse ellipse = footprintEllipse(
        mapping.uvStep(direction, footprint.rightDirection, distance) * size,
        mapping.uvStep(direction, footprint.upDirection, distance) * size);

    // Texels as wide as the ellipse, or as the gaps between the taps where it is too long for them. Close up, the
    // sharpest level stays, whose sampler doesn't blend texels; the taps then only smooth the edges between them.
    uint taps = footprint.maxAnisotropy;
    float level = log2(max(max(ellipse.shortLength, ellipse.longLength / taps), 1));

    float2 inset = min(EDGE_INSET / size, (mapping.uvMax - mapping.uvMin) * 0.5);
    float2 uvMin = mapping.uvMin + inset;
    float2 uvMax = mapping.uvMax - inset;
    float2 uvAxis = ellipse.longAxis / size;

    float3 colorSum = 0;
    float alphaSum = 0;
    float weightSum = 0;
    for (uint tap = 0; tap < taps; tap++)
    {
        float2 tapUv = clamp(uv + uvAxis * ((tap + 0.5) / taps - 0.5), uvMin, uvMax);
        float4 texel = atlas.SampleLevel(tapUv, level);
        // The root makes leaves and grass look fuller in the distance.
        float alpha = sqrt(texel.a);
        float weight = max(alpha, MIN_WEIGHT);
        colorSum += texel.rgb * weight;
        alphaSum += alpha;
        weightSum += weight;
    }
    return float4(colorSum / weightSum, alphaSum / taps);
}
