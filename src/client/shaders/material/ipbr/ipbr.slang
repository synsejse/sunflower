// Complementary Shaders' Integrated PBR+: guesses from the color of a texel, and from what it belongs to, how it
// reflects light and whether it glows. The images of vanilla have nothing but a color. All numbers are from there.
module ipbr;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import geometry.ray_traversal;
import material.brdf;
import material.surface_material;
__include ipbr_crafted;
__include ipbr_entities;
__include ipbr_ground;
__include ipbr_metals;
__include ipbr_plants;

// Of water and ice.
public static const float WATER_REFLECTANCE = 0.35;

float positive(float x)
{
    return max(x, 0);
}

float atMost1(float x)
{
    return min(x, 1);
}

float maxDifference(float3 color)
{
    return max3(abs(color.r - color.g), abs(color.g - color.b), abs(color.r - color.b));
}

// Whether a color is the one with these 8-bit channels.
bool isColor(float3 color, float red, float green, float blue)
{
    float3 difference = color - float3(red, green, blue) / 255;
    return dot(difference, difference) < 0.00001;
}

public struct IpbrMaterial
{
    // What is known of the texel.
    public SurfaceMaterial id;
    // Gamma-encoded. Materials also change it.
    public float3 color;
    public float alpha;
    public float3 tint;
    public uint textureIndex;
    public float2 uv;
    // From -1 to 1 across the quad's part of the texture.
    public float2 fromMiddle;
    // How many texels of it lie on either side of the middle.
    public float halfTexels;
    // Whether it is an item or something else that can be anywhere, rather than part of the terrain.
    public bool isMoving;
    public float3 worldPosition;
    // From 0 to 1 along each axis.
    public float3 placeInBlock;
    public float3 normal;
    public float distance;
    public float blockLight;
    public float skyLight;

    // What it is made of. The opposite of roughness, 0 for matte surfaces.
    public float smoothness = 0;
    // The other two are those of Gloss in brdf.slang.
    public float metalness = 0;
    public float reflectance = DEFAULT_REFLECTANCE;
    // In multiples of the color.
    public float emission = 0;
    // On top of that, gamma-encoded.
    public float3 addedGlow = 0;
    // How much it keeps puddles away.
    public float drainage = 0;

    // Group by group, because drivers turn a switch into one long chain of comparisons. The materials named here are
    // the first ones of theirs.
    [mutating] public void evaluate()
    {
        if (isBefore(SurfaceMaterial::Stone) || id == SurfaceMaterial::PlainObject)
            return;

        if (isBefore(SurfaceMaterial::Netherrack))
        {
            if (isBefore(SurfaceMaterial::OakPlanks))
                evaluateGround();
            else if (isBefore(SurfaceMaterial::Torchflower))
                evaluateWood();
            else if (isBefore(SurfaceMaterial::IronBars))
                evaluatePlant();
            else
                evaluateMetal();
        }
        else if (isBlock())
        {
            if (isBefore(SurfaceMaterial::Prismarine))
                evaluateOtherworldly();
            else if (isBefore(SurfaceMaterial::Lava))
                evaluateCrafted();
            else
                evaluateLight();
        }
        else if (isBefore(SurfaceMaterial::ArmorTrim))
            evaluateEntity();
        else
            evaluateItem();

        // Bright texels can get smoother than a mirror.
        smoothness = saturate(smoothness);
    }

    bool isBefore(SurfaceMaterial other)
    {
        return uint(id) < uint(other);
    }

    // As opposed to block entities, entities, items and what nothing is known of.
    public bool isBlock()
    {
        return id != SurfaceMaterial::Unknown && isBefore(SurfaceMaterial::PlainObject);
    }

    // The texture without tint or mip levels, so that its colors are exact.
    float3 texel(int2 offset = 0)
    {
        uint slot = NonUniformResourceIndex(textureIndex);
        uint width, height, levels;
        textures[slot].GetDimensions(0, width, height, levels);
        int2 position = clamp(int2(uv * float2(width, height)) + offset, 0, int2(width, height) - 1);
        return textures[slot].Load(int3(position, 0)).rgb;
    }

    // Of all the quad's texture. Vanilla's setting may leave it without mip levels, so one sample isn't enough.
    float3 averageTexel()
    {
        static const uint SIDE = 4;
        uint slot = NonUniformResourceIndex(textureIndex);
        uint width, height, levels;
        textures[slot].GetDimensions(0, width, height, levels);
        float2 extent = halfTexels / float2(width, height);
        float2 corner = uv - (fromMiddle + 1) * extent;

        float3 sum = 0;
        for (uint i = 0; i < SIDE * SIDE; i++)
        {
            float2 place = (float2(i % SIDE, i / SIDE) + 0.5) / SIDE;
            sum += textures[slot].SampleLevel(corner + 2 * extent * place, log2(2 * halfTexels / SIDE)).rgb;
        }
        return sum / (SIDE * SIDE);
    }

    // From the middle of the texture to the middle of the texel, squared.
    float fromMiddleSquared()
    {
        float2 position = (floor((fromMiddle + 1) * halfTexels) + 0.5) / halfTexels - 1;
        return dot(position, position);
    }

    // Along the axis where it is farthest. 1 at the edges of the texture.
    float fromMiddleToEdge()
    {
        return max(abs(fromMiddle.x), abs(fromMiddle.y));
    }

    // Along the axis where it is farthest. 0.5 at the block's faces.
    float fromBlockCenter()
    {
        float3 position = abs(placeInBlock - 0.5);
        return max3(position.x, position.y, position.z);
    }
};
