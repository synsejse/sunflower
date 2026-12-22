// What the surface that a ray hit is made of: Integrated PBR+ where MaterialClassifier knows it. Anything else looks
// matte and glows as far as it belongs to a block that does.
module hit_material;
import common.color;
import common.frame;
import common.math;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import lighting.emissive.light_grid;
import material.entity_effects;
import material.ipbr.ipbr;
import material.surface_material;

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
