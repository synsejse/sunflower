// What the surface that a ray hit is made of: Integrated PBR+ where MaterialClassifier knows it. Anything else looks
// matte and glows as far as it belongs to a block that does.
module hit_material;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.emissive.light_grid;
import material.entity_effects;
import material.ipbr.ipbr;
import material.surface_material;

// Complementary Shaders' relief reads the texture this far from a texel's middle, in texels.
static const float RELIEF_STEP = 1.0 / 8;
static const float RELIEF_THRESHOLD = 0.05;
static const float RELIEF_CLAMP = 0.2;
static const float RELIEF_HEIGHT = 2.5;
static const float GRAIN_STRENGTH = 0.27;

// What IpbrMaterial.evaluate needs to know. Without Integrated PBR+ it has nothing to do then.
IpbrMaterial materialOf(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    float4 texel = sampleSurface(hit, surface, direction, footprint);
    GeometryRecord record = geometryRecords[hit.record];
    uint width, height, levels;
    textures[NonUniformResourceIndex(record.textureIndex)].GetDimensions(0, width, height, levels);

    IpbrMaterial material = IpbrMaterial();
    material.id = SurfaceMaterial::Unknown;
    material.color = texel.rgb;
    material.alpha = texel.a;
    material.tint = surface.tint.rgb;
    material.textureIndex = record.textureIndex;
    material.uv = surface.uv;
    material.fromMiddle = (surface.uv - surface.uvMiddle) / max(surface.uvExtent, 1e-6);
    material.halfTexels = max(surface.uvExtent.x * width, 0.5);
    material.worldPosition = surface.position + frame.cameraWorldPosition;
    // A pot has straight sides and the plant diagonal ones, even when both take light from above.
    material.normal = isPlant(surface.foliage) ? surface.geometricNormal : surface.normal;
    material.distance = hit.distance;
    material.grazing = saturate(1 + dot(surface.normal, direction));
    material.blockLight = surface.blockLight;
    material.skyLight = surface.skyLight;
    if (frame.has(Feature::IntegratedPbr) && !hit.hasFlag(FLAG_UNLIT))
        material.id = loadMaterial(record, hit.triangle);
    return material;
}

float3 emittedRadiance(IpbrMaterial material, float blockGlow)
{
    if (material.id == SurfaceMaterial::Unknown)
        return emittedLight(material.color, blockGlow);
    if (material.emission <= 0)
        return 0;

    float daylight = smooth(material.skyLight) * (1 - frame.rainFactor) * frame.sunVisibility;
    float emission = material.emission * (1 - 0.25 * daylight);
    return gammaToLinear(material.color * emission + material.addedGlow) * frame.blockLightIntensity;
}

// What a ray finds where it ends, before any light falls on it.
public struct ShadedHit
{
    // Ready for the functions in foliage.slang.
    public Surface surface;
    public IpbrMaterial material;
    // How much the block or the entity glows by itself, as opposed to its material, from 0 to 1.
    public float glow;
    // Of the enchantment glint, only on hands.
    public float3 glint;

    public __init(SceneHit hit, float3 direction, RayFootprint footprint)
    {
        surface = foliageSurface(hit.surface(direction));
        material = materialOf(hit, surface, direction, footprint);
        material.evaluate();
        material.color = withEntityEffects(surface, material.color * foliageTint(surface));
        // Hands are fully lit by vanilla when the player stands in a torch, and don't glow for that.
        bool isHand = hit.hasFlag(FLAG_HAND);
        glint = isHand ? glintLight(surface) : 0;
        if (isHand)
            glow = 0;
        else if (hit.hasFlag(FLAG_DYNAMIC))
            glow = selfLitGlow(surface);
        else
            glow = blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
    }

    // Light that it gives off, linear.
    public float3 emission()
    {
        return emittedRadiance(material, glow) + glint;
    }
};

float reliefStep(float brightness, uint slot, float2 uv)
{
    float difference = brightness - length(textures[slot].SampleLevel(uv, 0).rgb);
    float beyond = max(abs(difference) - RELIEF_THRESHOLD, 0);
    return clamp(sign(difference) * beyond, -RELIEF_CLAMP, RELIEF_CLAMP);
}

// Makes the texture of a block look less flat, up close: noise over it, and edges between its texels.
public void addRelief(Surface surface, float footprint, inout IpbrMaterial material, inout float3 normal)
{
    if (!frame.has(Feature::TextureRelief) || !material.isBlock())
        return;

    uint slot = NonUniformResourceIndex(material.textureIndex);
    uint width, height, levels;
    textures[slot].GetDimensions(0, width, height, levels);
    float2 size = float2(width, height);
    float texelsPerPixel = footprint * surface.uvDensity * sqrt(size.x * size.y);

    float mipLevel = log2(max(texelsPerPixel, 1));
    float3 block = floor(material.worldPosition + 0.001);
    float2 coordinate = floor(surface.uvMiddle / 16 * 64 * size) / 64 / 3 + 0.84 * (block.xz + block.y);
    float grain = material.grain * GRAIN_STRENGTH * max(1 - dot(material.color, material.color) * 0.3, 0)
        * max(1 - mipLevel * 0.25, 0);
    material.color *= pow(sampleNoise(coordinate).r + 0.6, grain);

    // A plant takes light from above. Its quad's bitangent can point straight down and cancel that normal.
    if (isPlant(surface.foliage))
        return;

    float2 offset = max(RELIEF_STEP, texelsPerPixel) / size;
    float brightness = length(textures[slot].SampleLevel(surface.uv, 0).rgb);
    float2 slope = 0;
    for (int side = -1; side <= 1; side += 2)
    {
        // Never into the neighbours on the atlas.
        float2 uv = surface.uv + side * offset;
        bool2 isInside = abs(uv - surface.uvMiddle) < surface.uvExtent;
        if (isInside.x)
            slope.x += side * reliefStep(brightness, slot, float2(uv.x, surface.uv.y));
        if (isInside.y)
            slope.y += side * reliefStep(brightness, slot, float2(surface.uv.x, uv.y));
    }

    slope = clamp(slope * RELIEF_HEIGHT * RELIEF_STEP / max(RELIEF_STEP, texelsPerPixel), -1, 1);
    normal = normalize(normal + surface.tangent * slope.x + surface.bitangent * slope.y);
}
