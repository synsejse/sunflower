// Rain on the ground: Complementary Shaders' puddles, which turn the ground dark and give it a smooth surface, and rings
// around the drops that fall into them.
module wet_puddles;
import frame;
import ipbr;
import noise_texture;
import terrain;
import tracing;

// How fast waves travel across puddles.
static const float WAVE_SPEED = 0.03;
static const float WAVE_HEIGHT = 0.03;
// How much light water takes from ground that soaks it up.
static const float POROUS_DARKENING = 0.35;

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

static const float ROOF_BIAS = 1e-2;

// Glass keeps the rain away too, its holes included. Entities don't: their puddles would come and go as they pass.
bool isUnderRoof(inout RayQuery<RAY_FLAG_NONE> query, Surface surface)
{
    RayDesc ray = { surface.position + surface.geometricNormal * ROOF_BIAS, 0, float3(0, 1, 0), MAX_DISTANCE };
    query.TraceRayInline(scene, RAY_FLAG_FORCE_NON_OPAQUE | RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH,
        MASK_OPAQUE | MASK_TRANSLUCENT, ray);
    while (query.Proceed())
    {
        uint record = query.CandidateInstanceID() + query.CandidateGeometryIndex();
        if ((geometryRecords[record].flags & FLAG_DYNAMIC) == 0)
            query.CommitNonOpaqueTriangleHit();
    }
    return query.CommittedStatus() != COMMITTED_NOTHING;
}

// How much of a puddle there is at a place, from 0 to 1.
float puddleShape(float2 position)
{
    float2 coordinate = position * 0.005;
    float form = sampleNoise(coordinate).b * 3 + sampleNoise(coordinate * 0.5).b * 5
        + sampleNoise(coordinate * 0.25).b * 8;
    return saturate(form * (easeOut2(frame.rainFactor) * 0.5625 + 0.4375) - 7);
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

// Puts a puddle on a surface if there is one. `normal` is the one to shade it with.
public void addPuddle(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout IpbrMaterial material,
                      inout float3 normal)
{
    if (!frame.hasMaterials(MATERIALS_PUDDLES) || frame.dimension != DIM_OVERWORLD)
        return;

    // Open to the sky, away from lamps, and level.
    float lightShare = max(surface.skyLight * 32 - 31, 0) * saturate((1 - 1.15 * surface.blockLight) * 10);
    float levelShare = pow2(max(surface.geometricNormal.y - 0.5, 0) * 2);
    float rainShare = saturate(1 - frame.inDry - frame.inSnowy);
    float amount = lightShare * levelShare * rainShare;
    if (pow4(frame.rainFactor) * amount - material.drainage <= 1e-5)
        return;

    float2 position = material.worldPosition.xz;
    amount *= puddleShape(position);
    if (amount <= 0 || isUnderRoof(query, surface))
        return;

    float lowSun = 1 - frame.noonFactor;
    float porosity = 1 - saturate(material.smoothness);
    material.color *= 1 - POROUS_DARKENING * porosity * amount;
    material.highlightSmoothness = lerp(material.highlightSmoothness, 0.7 - frame.rainFactor * 0.3, amount);
    material.highlightStrength = lerp(material.highlightStrength, 1.5 - material.subsurface * 0.6 * lowSun, amount);
    material.smoothness = lerp(material.smoothness, 1, easeOut2(amount));

    float2 slope = waves(position) + dropRings(position, material.distance);
    float3 water = normalize(float3(slope.x, 1, slope.y));
    water = normalize(lerp(surface.geometricNormal, water, frame.rainFactor));
    normal = normalize(lerp(normal, water, easeOut2(amount) * 0.98));
}
