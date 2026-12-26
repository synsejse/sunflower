// What the surface that a ray hit is made of: Integrated PBR+ where MaterialClassifier knows it. Anything else looks
// matte and glows as far as it belongs to a block that does.
module hit_material;
import common.color;
import common.frame;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.emissive.light_grid;
import material.entity_effects;
import material.ipbr.ipbr;
import material.surface_material;

// An item is wherever it happens to be, which must not change its look as it moves. This is off the middle, where
// amethyst glows the most.
static const float3 PLACE_IN_MOVING_BLOCK = float3(0.7, 0.5, 0.5);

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
    material.fromMiddle = (surface.uv - surface.mapping.uvMiddle) / max(surface.mapping.uvExtent, 1e-6);
    material.halfTexels = max(surface.mapping.uvExtent.x * width, 0.5);
    material.isMoving = hit.hasFlag(FLAG_DYNAMIC);
    material.worldPosition = material.isMoving
        ? PLACE_IN_MOVING_BLOCK : surface.position + frame.cameraWorldPosition;
    material.placeInBlock = frac(material.worldPosition);
    // A pot has straight sides and the plant diagonal ones, even when both take light from above.
    material.normal = surface.foliage == Foliage::Plant ? surface.geometricNormal : surface.normal;
    material.distance = hit.distance;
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

    return gammaToLinear(material.color * material.emission + material.addedGlow) * frame.blockLightIntensity;
}

// What a ray finds where it ends, before any light falls on it.
public struct ShadedHit
{
    // Ready for the functions in foliage.slang.
    public Surface surface;
    public IpbrMaterial material;
    // How much the block or the entity glows by itself, as opposed to its material, from 0 to 1.
    public float glow;
    // On top of that, linear: of the enchantment glint on hands, and of what is lit up although its material isn't.
    public float3 addedLight;

    public __init(SceneHit hit, float3 direction, RayFootprint footprint)
    {
        this = ShadedHit(hit, hit.surface(direction), direction, footprint);
    }

    public __init(SceneHit hit, Surface hitSurface, float3 direction, RayFootprint footprint)
    {
        surface = hitSurface;
        bool isLeaf = surface.foliage == Foliage::Leaves;
        surface = foliageSurface(surface);
        material = materialOf(hit, surface, direction, footprint);
        material.evaluate();
        // Water runs off them.
        if (isLeaf)
            material.drainage = 1;
        material.color = withEntityEffects(surface, material.color);
        // Hands are fully lit by vanilla when the player stands in a torch, and don't glow for that.
        bool isHand = hit.hasFlag(FLAG_HAND);
        addedLight = 0;
        if (isHand)
        {
            glow = 0;
            addedLight = glintLight(surface);
        }
        else if (hit.hasFlag(FLAG_DYNAMIC))
        {
            glow = selfLitGlow(surface);
            // Integrated PBR+ doesn't know of glowing item frames, fire on armor, and glowing parts of mods' items.
            if (material.id != SurfaceMaterial::Unknown && material.emission <= 0)
                addedLight = fullGlow(material.color, glow);
        }
        else
        {
            glow = blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
            // Integrated PBR+ knows better how much vanilla's own plants and ores glow.
            if (surface.ownLight > 0 && material.emission <= 0)
                addedLight = fullGlow(material.color, SELF_LIT_GLOW * surface.ownLight);
        }
    }

    // Light that it gives off, linear.
    public float3 emission()
    {
        return emittedRadiance(material, glow) + addedLight;
    }
};
