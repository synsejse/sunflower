// Rain on the ground: Complementary Shaders' puddles and rings around the drops that fall into them. Between them and
// dry ground lies damp ground, and their edges follow its texels, of which the dark ones lie lowest.
module wet_puddles;
import common.frame;
import common.math;
import common.noise;
import common.noise_texture;
import geometry.ray_traversal;
import geometry.terrain;
import material.ipbr.ipbr;

// How fast waves travel across puddles.
static const float WAVE_SPEED = 0.03;
static const float WAVE_HEIGHT = 0.03;
// How much light water takes from ground that soaks it up.
static const float POROUS_DARKENING = 0.35;
// What damp ground reflects, compared to water.
static const float DAMP_REFLECTANCE = 0.15;

// Rain falls at a slant, so it gets a little way below a roof: farther the higher that is.
static const uint RAIN_RAYS = 4;
static const float RAIN_SPREAD = 0.25;

// Water levels, with that of the ground around 0. Where no rain falls it is at DRY_LEVEL, and deeper than FULL_LEVEL
// makes no difference.
static const float DRY_LEVEL = -1;
static const float DAMP_LEVEL = 0.4;
static const float FULL_LEVEL = 1.5;
// From where a texel begins to be covered by water to where nothing is left of it.
static const float SHORE = 0.9;
static const float TEXEL_HEIGHT = 1;
static const float MAX_TEXEL_HEIGHT = 0.3;
// Ground without much of a texture gets an uneven edge too.
static const float DITHER_HEIGHT = 0.35;
static const float TEXELS_PER_BLOCK = 16;
// The mip level at which a texture of that size is down to its average.
static const uint AVERAGE_MIP = 4;

// Each drop has a square of its own to fall into, in two layers.
static const float DROPS_PER_BLOCK = 2;
static const uint DROP_LAYERS = 2;
static const float DROPS_PER_SECOND = 1.4;
static const float RING_RADIUS = 0.3;
static const float RING_WIDTH = 0.05;
static const float RING_HEIGHT = 0.12;
// Farther away rings would only flicker.
static const float RING_DISTANCE = 24;
static const float NOISE_TEXELS = 128;

// Glass keeps the rain away too, its holes included. Entities don't: their puddles would come and go as they pass.
struct RoofFilter : IHitFilter
{
    [mutating]
    bool stopsAt(SceneHit hit)
    {
        return !hit.hasFlag(FLAG_DYNAMIC);
    }
};

// The share of the rain that reaches a place. `noise` turns the rays, so that their steps become a dither. The first
// two are opposite and the most slanted ones. Where both find the sky, so would nearly all others.
float rainShare(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float noise)
{
    uint arriving = 0;
    for (uint i = 0; i < RAIN_RAYS; i++)
    {
        if (i == 2 && arriving == 2)
            return 1;

        float angle = PI * (i + i / 2 * 0.5 + noise);
        float slant = RAIN_SPREAD * sqrt(1 - (i + 0.5) / RAIN_RAYS);
        float3 direction = normalize(float3(cos(angle) * slant, 1, sin(angle) * slant));
        RayDesc ray = { surface.rayOrigin(direction), 0, direction, MAX_DISTANCE };
        RoofFilter filter = {};
        if (!traverse(query, ray, RAY_FLAG_FORCE_NON_OPAQUE | RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH,
            MASK_OPAQUE | MASK_TRANSLUCENT, filter).exists())
            arriving++;
    }
    return float(arriving) / RAIN_RAYS;
}

// How high the water would stand under the open sky.
float waterLevel(float2 position)
{
    float2 coordinate = position * 0.005;
    float form = sampleNoise(coordinate).b * 3 + sampleNoise(coordinate * 0.5).b * 5
        + sampleNoise(coordinate * 0.25).b * 8;
    return min(form * (easeOut2(frame.rainFactor) * 0.5625 + 0.4375) - 7, FULL_LEVEL);
}

// How far a texel stands out from the rest of its block, judged by how bright it is. Nothing is left of that at a
// distance, where a pixel holds many.
float texelHeight(Surface surface, IpbrMaterial material, float footprint)
{
    uint slot = NonUniformResourceIndex(material.textureIndex);
    uint width, height, levels;
    textures[slot].GetDimensions(0, width, height, levels);
    float mipLevel = log2(max(footprint * surface.uvDensity * sqrt(float(width) * height), 1));
    float average = length(textures[slot].SampleLevel(surface.uvMiddle, min(levels - 1, AVERAGE_MIP)).rgb);
    float brightness = length(textures[slot].SampleLevel(surface.uv, mipLevel).rgb);
    return clamp((brightness - average) * TEXEL_HEIGHT, -MAX_TEXEL_HEIGHT, MAX_TEXEL_HEIGHT);
}

// Slope of the water, along x and z.
float2 waves(float2 position)
{
    float2 coordinate = position * 0.1;
    float wind = frame.seconds * WAVE_SPEED;
    float2 first = sampleNoise(coordinate + wind).rg;
    float2 second = sampleNoise(coordinate + wind * float2(-1.5, -1)).rg;
    return (first + second - 1) * WAVE_HEIGHT;
}

float2 dropRings(float2 position, float distance)
{
    float nearness = saturate(1 - distance / RING_DISTANCE);
    if (nearness <= 0)
        return 0;

    float2 slope = 0;
    for (uint layer = 0; layer < DROP_LAYERS; layer++)
    {
        float2 scaled = position * DROPS_PER_BLOCK + layer * 0.5;
        float2 square = floor(scaled);
        float2 noiseTexel = square + 0.5 + layer * float2(53, 91);
        float age = frame.seconds * DROPS_PER_SECOND + sampleNoise(noiseTexel / NOISE_TEXELS).r;
        // Every drop falls somewhere else, but never so close to the edge that its ring would be cut off.
        float2 offset = sampleNoise((noiseTexel + floor(age) * float2(37, 17)) / NOISE_TEXELS).rb;
        float2 fromDrop = scaled - square - lerp(RING_RADIUS, 1 - RING_RADIUS, offset);

        float radius = length(fromDrop);
        float ring = (radius - frac(age) * RING_RADIUS) / RING_WIDTH;
        slope += fromDrop / max(radius, 1e-3) * ring * exp(-ring * ring) * (1 - frac(age));
    }
    return slope * RING_HEIGHT * nearness * frame.rainFactor;
}

// Makes a surface wet if rain falls on it. `footprint` is how wide a pixel is there, and `normal` the one to shade it
// with.
public void addPuddle(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float footprint,
                      inout IpbrMaterial material, inout float3 normal)
{
    if (!frame.has(Feature::RainPuddles) || frame.dimension != Dimension::Overworld)
        return;

    // Away from lamps, level, and not deep inside, which the rays make sure of.
    float exposure = saturate(surface.skyLight * 8 - 6) * saturate((1 - 1.15 * surface.blockLight) * 10);
    exposure *= pow2(max(surface.geometricNormal.y - 0.5, 0) * 2);
    exposure *= saturate(1 - frame.inDry - frame.inSnowy) * saturate(frame.rainFactor * 4);
    exposure -= material.drainage;
    if (exposure <= 0)
        return;

    float2 position = material.worldPosition.xz;
    float level = waterLevel(position);
    if (level <= DRY_LEVEL)
        return;

    // The same in every frame, so that the denoiser and TAA have nothing to smear.
    float2 dither = spatiotemporalNoise(uint2(int2(floor(position * TEXELS_PER_BLOCK))), 0);
    exposure *= rainShare(query, surface, dither.x);
    level = lerp(DRY_LEVEL, level, exposure);
    float damp = smoothstep(DRY_LEVEL, DAMP_LEVEL, level);
    if (damp <= 0)
        return;

    float ground = texelHeight(surface, material, footprint) + (dither.y - 0.5) * DITHER_HEIGHT;
    float water = smoothstep(ground, ground + SHORE, level);

    float lowSun = 1 - frame.noonFactor;
    float porosity = 1 - saturate(material.smoothness);
    material.color *= 1 - POROUS_DARKENING * porosity * damp;
    material.highlightSmoothness = lerp(material.highlightSmoothness, 0.7 - frame.rainFactor * 0.3, water);
    material.highlightStrength = lerp(material.highlightStrength, 1.5 - material.subsurface * 0.6 * lowSun, water);
    // The inverse of MaterialResponse.reflectance, as smoothness alone would jump to nearly all of it at the edge.
    float reflecting = lerp(damp * DAMP_REFLECTANCE, 1, water);
    material.smoothness = lerp(material.smoothness, 1, 1 - sqrt(1 - reflecting));

    float2 slope = waves(position) + dropRings(position, material.distance);
    float3 waterNormal = normalize(float3(slope.x, 1, slope.y));
    waterNormal = normalize(lerp(surface.geometricNormal, waterNormal, frame.rainFactor));
    normal = normalize(lerp(normal, waterNormal, water * 0.98));
}
