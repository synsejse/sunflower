// Plants and leaves are so thin that light of the sun and the moon shines through them. These are Complementary
// Unbound's formulas for it, with traced shadows in place of its shadow maps.
module foliage;
import common.color;
import common.frame;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.surface_lighting;
import sky.atmosphere;
import translucency.translucent_rays;

// Blocks within which other foliage casts no shadow, as it is most likely a part of the same plant. Shadow maps have to
// be this lenient to keep foliage from shading itself.
static const float LEAF_SHADOW_GAP = 0.45;
static const float PLANT_SHADOW_GAP = 0.26;
static const float MIN_SHADOW_GAP = 0.02;
// More than wind ever moves foliage, along each axis.
static const float MAX_SUN_OFFSET = 0.125;
static const float SUN_OFFSET_STEPS = 511;
// How far light of nearby blocks reaches around plants, as a cosine.
static const float EMITTER_WRAP = 0.5;
// Above the last one the motion vector image's alpha means something else.
static const float FOLIAGE_CODE_STEP = 0.125;
static const float MAX_FOLIAGE_CODE = 0.5;

public bool isPlant(Foliage foliage)
{
    return foliage == Foliage::Plant || foliage == Foliage::PlainPlant;
}

// For the alpha of the motion vector image, where dynamic geometry has a 1.
public float encodeFoliage(Foliage foliage)
{
    return uint(foliage) * FOLIAGE_CODE_STEP;
}

public Foliage decodeFoliage(float code)
{
    return code <= MAX_FOLIAGE_CODE ? Foliage(uint(code / FOLIAGE_CODE_STEP + 0.5)) : Foliage::None;
}

// With the upward shading normal NRD would blur light between plants at the same height, however far apart.
// writeNormals puts the triangle's normal in NORMAL_ROUGHNESS for NRD. loadVisibleSurface swaps the two back.
public void swapPlantNormals(Foliage foliage, inout float3 normal, inout float3 metaNormal)
{
    if (!isPlant(foliage))
        return;

    float3 saved = normal;
    normal = metaNormal;
    metaNormal = saved;
}

// Makes a surface ready for everything below. With the setting off, foliage becomes a surface like any other.
public Surface foliageSurface(Surface surface)
{
    if (!frame.has(Feature::FoliageSubsurface))
        surface.foliage = Foliage::None;
    if (isPlant(surface.foliage))
        surface.normal = float3(0, 1, 0);
    return surface;
}

// For the color of the surface, before decoding it. Lighter on one side than on the other, so that flat quads look as
// if they had some depth.
public float foliageTint(Surface surface)
{
    return surface.foliage == Foliage::Plant ? 0.97 - 0.2 * surface.foliageSide : 1;
}

// Nearby grass would look too dark next to the ground around noon.
float plantBoost(Foliage foliage, float distance)
{
    return foliage == Foliage::Plant ? 1 + 0.004 * frame.noonFactor * max(80 - distance, 0) : 1;
}

// What foliage gets of the light from frame.lightDirection where nothing shades it, in place of directRadiance times
// directCosine. It doesn't matter which side it comes from. `distance` is from the camera.
public float3 foliageSunlight(Foliage foliage, float3 normal, float distance)
{
    if (isPlant(foliage))
        return celestialLight(plantBoost(foliage, distance)) * frame.sunIntensity;

    // Only enough shade to tell the sides of a block apart.
    float shade = (0.75 + 0.25 * normal.y) * (1 - 0.1 * normal.x * normal.x) * (1 + 0.075 * abs(normal.z));
    float eastWestBoost = frame.dimension == Dimension::Overworld ? 1 + 0.75 * normal.x * normal.x : 1;
    return celestialLight(eastWestBoost) * frame.sunIntensity * shade * shade;
}

// Light from frame.lightDirection on a surface of any kind that nothing shades, over pi. `distance` is from the camera.
public float3 sunlightOn(Foliage foliage, float3 normal, float distance)
{
    return foliage != Foliage::None
        ? foliageSunlight(foliage, normal, distance)
        : directRadiance() * directCosine(normal);
}

// Adds the glow of foliage in front of the sun or the moon to its lit color. Complementary Unbound mixes it
// gamma-encoded. `view` points to the viewer, `visibility` is that of the light.
public float3 addTransmittedLight(float3 litColor, Foliage foliage, float3 view, float distance, float3 visibility)
{
    if (foliage == Foliage::None || foliage == Foliage::Vine || all(visibility <= 0)
        || frame.dimension != Dimension::Overworld || frame.cameraMedium == Medium::Water)
        return litColor;

    float scattered = pow(saturate(dot(-view, frame.lightDirection)), 10) * (isPlant(foliage) ? 0.8 : 0.6);
    float3 glow = skyPalette.highlight * scattered * plantBoost(foliage, distance) * visibility;
    return gammaToLinear(linearToGamma(litColor) + glow);
}

// The share that plants get of light from nearby blocks. It reaches around them, where a plain cosine would leave their
// lower halves dark next to a lit torch.
public float emitterCosine(Foliage foliage, float3 normal, float3 direction)
{
    float cosLight = dot(normal, direction);
    return isPlant(foliage) ? saturate((cosLight + EMITTER_WRAP) / (1 + EMITTER_WRAP)) : max(cosLight, 0);
}

// Where the ray of foliageSunTint starts. Foliage is shaded as if there was no wind: where light only grazes leaves,
// the slightest wave would otherwise cover or uncover whole blocks of them, which looks like shadows that don't belong
// to them.
public float3 foliageSunOrigin(SceneHit hit, Surface surface)
{
    float3 position = surface.position;
    float3 geometricNormal = surface.geometricNormal;
    loadResting(geometryRecords[hit.record], hit.triangle, hit.barycentrics, position, geometricNormal);
    return rayOriginOn(position, geometricNormal, frame.lightDirection);
}

// For the 10 bit channels of an image: how far foliageSunOrigin is from the surface.
public float4 packSunOffset(float3 offset)
{
    float3 steps = round(clamp(offset / MAX_SUN_OFFSET, -1, 1) * SUN_OFFSET_STEPS);
    return float4((steps + SUN_OFFSET_STEPS) / 1023, 0);
}

public float3 unpackSunOffset(float4 packed)
{
    return (packed.xyz * 1023 - SUN_OFFSET_STEPS) / SUN_OFFSET_STEPS * MAX_SUN_OFFSET;
}

// How close other foliage may be without shading this one. Indoors the gap closes, so that no light leaks in.
public float foliageShadowGap(Foliage foliage, float3 geometricNormal, float skyLight)
{
    float gap = 0;
    if (foliage == Foliage::Leaves)
        gap = LEAF_SHADOW_GAP;
    else if (isPlant(foliage))
        gap = PLANT_SHADOW_GAP * abs(dot(geometricNormal, frame.lightDirection));
    return max(gap * smoothstep(0, 1, skyLight), MIN_SHADOW_GAP);
}

// How much of sunlightOn gets to a surface that a ray has hit.
public float3 sunShareOn(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, Surface surface)
{
    float3 tint = surface.foliage != Foliage::None
        ? foliageSunTint(query, foliageSunOrigin(hit, surface), surface.skyLight,
            foliageShadowGap(surface.foliage, surface.geometricNormal, surface.skyLight))
        : sunTint(query, surface.rayOrigin(frame.lightDirection), surface.skyLight);
    return celestialShare(tint);
}
