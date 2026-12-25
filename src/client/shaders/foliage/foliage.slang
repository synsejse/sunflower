// Plants and leaves are so thin that light shines through them. Particles are lit much like them.
module foliage;
import common.frame;
import common.math;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.surface_lighting;

// The share of light on the back of a leaf that comes out in front.
static const float TRANSMITTANCE = 0.45;
// Blades of a plant stand upright and face every way around. This is the cosine to a light at their height, with what
// comes through from behind, as the average over all of them.
static const float BLADE_COSINE = (1 + TRANSMITTANCE) / PI;
// How much sunlight goes on behind one quad of a plant: less than comes out of it, as its color takes a share too.
static const float SHARE_BEHIND_PLANTS = 0.25;
// How much of it goes on straight: the asymmetry of Henyey and Greenstein's phase function.
static const float FORWARD_SCATTER = 0.5;
static const float MAX_GLOW = 4;
// Above the last one the motion vector image's alpha means something else.
static const float FOLIAGE_CODE_STEP = 0.125;
static const float MAX_FOLIAGE_CODE = 0.5;

// For the alpha of the motion vector image, where dynamic geometry other than particles has MOTION_DYNAMIC.
public float encodeFoliage(Foliage foliage)
{
    return foliage == Foliage::Particle ? MOTION_PARTICLE : uint(foliage) * FOLIAGE_CODE_STEP;
}

public Foliage decodeFoliage(float code)
{
    if (code <= MAX_FOLIAGE_CODE)
        return Foliage(uint(code / FOLIAGE_CODE_STEP + 0.5));
    return code == MOTION_PARTICLE ? Foliage::Particle : Foliage::None;
}

// With the upward shading normal NRD would blur light between plants at the same height, however far apart.
// writeNormals puts the triangle's normal in NORMAL_ROUGHNESS for NRD. loadVisibleSurface swaps the two back.
public void swapPlantNormals(Foliage foliage, inout float3 normal, inout float3 metaNormal)
{
    if (foliage != Foliage::Plant)
        return;

    float3 saved = normal;
    normal = metaNormal;
    metaNormal = saved;
}

// Makes a surface ready for everything below. With the setting off, foliage becomes a surface like any other. Plants
// are lit like the ground they stand on, as crossed quads would show their own angles.
public Surface foliageSurface(Surface surface)
{
    if (!frame.has(Feature::FoliageSubsurface) && surface.foliage != Foliage::Particle)
        surface.foliage = Foliage::None;
    if (surface.foliage == Foliage::Plant)
        surface.normal = float3(0, 1, 0);
    return surface;
}

// How much sunlight goes on behind foliage. Plants would otherwise throw black shadows onto themselves, where one of
// their quads crosses the other. Trees have enough leaves to stop it.
public float shareBehind(Foliage foliage)
{
    return foliage == Foliage::Plant && frame.has(Feature::FoliageSubsurface) ? SHARE_BEHIND_PLANTS : 0;
}

// What a leaf adds to the cosine to a light by letting it through from behind.
float transmittedCosine(Foliage foliage, float3 geometricNormal, float3 light)
{
    // The leaves of a block lie every which way, so light from anywhere meets as many of them.
    if (foliage == Foliage::Leaves)
        return TRANSMITTANCE * 0.5;
    return foliage == Foliage::Plant ? TRANSMITTANCE * max(-dot(geometricNormal, light), 0) : 0;
}

// Lamps are often beside plants or below them, where the ground's normal would leave them dark next to a bright wall.
public float emitterCosine(Foliage foliage, float3 normal, float3 geometricNormal, float3 light)
{
    if (foliage == Foliage::Plant || foliage == Foliage::Particle)
        return max(light.y, -TRANSMITTANCE * light.y) + BLADE_COSINE * length(light.xz);
    return max(dot(normal, light), 0) + transmittedCosine(foliage, geometricNormal, light);
}

// Light from frame.lightDirection on a surface that nothing shades, over pi. `glow` is that of glowTowards.
public float3 sunlightOn(Foliage foliage, float3 normal, float3 geometricNormal, float glow = 1)
{
    return directRadiance()
        * (directCosine(normal) + transmittedCosine(foliage, geometricNormal, frame.lightDirection) * glow);
}

// How much brighter than on average a leaf in front of the sun or the moon looks. `view` points to the viewer.
public float glowTowards(float3 view)
{
    float squared = FORWARD_SCATTER * FORWARD_SCATTER;
    float spread = 1 + squared - 2 * FORWARD_SCATTER * dot(-view, frame.lightDirection);
    return lerp(1, min((1 - squared) / (spread * sqrt(spread)), MAX_GLOW), 0.5);
}
