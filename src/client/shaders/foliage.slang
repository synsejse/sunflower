// Plants and leaves are so thin that light of the sun and the moon shines through them. These are Complementary
// Unbound's formulas for it, with traced shadows in place of its shadow maps.
module foliage;
import atmosphere;
import color;
import frame;
import terrain;
import tracing;

// Surface.foliage, in the order of FoliageType.Shading.
public static const uint FOLIAGE_NONE = 0;
// Grass, flowers and crops. They are lit like the ground they grow on, whichever way their quads face.
static const uint FOLIAGE_PLANT = 1;
// The same without the variation that hides how flat they are.
static const uint FOLIAGE_PLAIN_PLANT = 2;
static const uint FOLIAGE_LEAVES = 3;
static const uint FOLIAGE_VINE = 4;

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

public bool isPlant(uint foliage)
{
    return foliage == FOLIAGE_PLANT || foliage == FOLIAGE_PLAIN_PLANT;
}

// For the alpha of the motion vector image, where dynamic geometry has a 1.
public float encodeFoliage(uint foliage)
{
    return foliage * FOLIAGE_CODE_STEP;
}

public uint decodeFoliage(float code)
{
    return code <= MAX_FOLIAGE_CODE ? uint(code / FOLIAGE_CODE_STEP + 0.5) : FOLIAGE_NONE;
}

// Makes a surface ready for everything below. With the setting off, foliage becomes a surface like any other.
public Surface foliageSurface(Surface surface)
{
    if (frame.foliageSubsurface == 0)
        surface.foliage = FOLIAGE_NONE;
    if (isPlant(surface.foliage))
        surface.normal = float3(0, 1, 0);
    return surface;
}

// For the color of the surface, before decoding it. Lighter on one side than on the other, so that flat quads look as
// if they had some depth.
public float foliageTint(Surface surface)
{
    return surface.foliage == FOLIAGE_PLANT ? 0.97 - 0.2 * surface.foliageSide : 1;
}

// Nearby grass would look too dark next to the ground around noon.
float plantBoost(uint foliage, float distance)
{
    return foliage == FOLIAGE_PLANT ? 1 + 0.004 * frame.noonFactor * max(80 - distance, 0) : 1;
}

// What foliage gets of the light from frame.lightDirection where nothing shades it, in place of directRadiance times
// directCosine. It doesn't matter which side it comes from. `distance` is from the camera.
public float3 foliageSunlight(uint foliage, float3 normal, float distance)
{
    if (isPlant(foliage))
        return celestialLight(plantBoost(foliage, distance)) * frame.sunIntensity;

    // Only enough shade to tell the sides of a block apart.
    float shade = (0.75 + 0.25 * normal.y) * (1 - 0.1 * normal.x * normal.x) * (1 + 0.075 * abs(normal.z));
    float eastWestBoost = frame.dimension == DIM_OVERWORLD ? 1 + 0.75 * normal.x * normal.x : 1;
    return celestialLight(eastWestBoost) * frame.sunIntensity * shade * shade;
}

// Adds the glow of foliage in front of the sun or the moon to its lit color. Complementary Unbound mixes it
// gamma-encoded. `view` points to the camera, `visibility` is that of the light.
public float3 addTransmittedLight(float3 litColor, uint foliage, float3 view, float distance, float3 visibility)
{
    if (foliage == FOLIAGE_VINE || all(visibility <= 0) || frame.dimension != DIM_OVERWORLD
        || frame.cameraMedium == MEDIUM_WATER)
        return litColor;

    float scattered = pow(saturate(dot(-view, frame.lightDirection)), 10) * (isPlant(foliage) ? 0.8 : 0.6);
    float3 color = normalize(pow(max(lightColor(), 1e-4), 0.37))
        * (0.3 + 1.5 * squared(frame.sunVisibility)) * (1 - 0.85 * frame.rainFactor);
    float3 strength = scattered * plantBoost(foliage, distance) * visibility * frame.lightStrength
        * highlightStrength() * frame.sunIntensity;
    return gammaToLinear(linearToGamma(litColor) + color * strength);
}

// The share that plants get of light from nearby blocks. It reaches around them, where a plain cosine would leave their
// lower halves dark next to a lit torch.
public float emitterCosine(uint foliage, float3 normal, float3 direction)
{
    float cosLight = dot(normal, direction);
    return isPlant(foliage) ? saturate((cosLight + EMITTER_WRAP) / (1 + EMITTER_WRAP)) : max(cosLight, 0);
}

// Where a ray to a light starts from a point on foliage: always on the light's side.
public float3 foliageRayOrigin(float3 position, float3 geometricNormal, float3 direction, float bias)
{
    return position + geometricNormal * (dot(geometricNormal, direction) >= 0 ? bias : -bias);
}

// Where the ray of isFoliageShaded starts. Foliage is shaded as if there was no wind: where light only grazes leaves,
// the slightest wave would otherwise cover or uncover whole blocks of them, which looks like shadows that don't belong
// to them.
public float3 foliageSunOrigin(SceneHit hit, Surface surface, float bias)
{
    float3 position = surface.position;
    float3 geometricNormal = surface.geometricNormal;
    loadResting(geometryRecords[hit.record], hit.triangle, hit.barycentrics, position, geometricNormal);
    return foliageRayOrigin(position, geometricNormal, frame.lightDirection, bias);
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

// Whether something keeps the light from frame.lightDirection off foliage, seen from foliageSunOrigin. Indoors the gap
// closes, so that no light leaks in.
public bool isFoliageShaded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, uint foliage, float3 geometricNormal,
                            float skyLight)
{
    float gap = 0;
    if (foliage == FOLIAGE_LEAVES)
        gap = LEAF_SHADOW_GAP;
    else if (isPlant(foliage))
        gap = PLANT_SHADOW_GAP * abs(dot(geometricNormal, frame.lightDirection));
    gap = max(gap * smoothstep(0, 1, skyLight), MIN_SHADOW_GAP);

    RayDesc ray = { origin, 0, frame.lightDirection, MAX_DISTANCE };
    query.TraceRayInline(scene, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        MASK_FOLIAGE_SHADOW, ray);
    while (query.Proceed())
    {
        SceneHit candidate = candidateHit(query);
        Surface surface = candidate.surface(frame.lightDirection);
        if (surface.foliage != FOLIAGE_NONE && candidate.distance < gap)
            continue;

        if (sampleSurface(candidate, surface, 0).a >= cutoutAlpha(geometryRecords[candidate.record]))
            query.CommitNonOpaqueTriangleHit();
    }
    return query.CommittedStatus() != COMMITTED_NOTHING;
}
