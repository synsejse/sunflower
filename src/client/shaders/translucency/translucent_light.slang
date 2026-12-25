// How water, glass, ice and the like take light. They scatter it, so some of what falls on one side shows on the
// other: the sun or a lamp makes the stained glass before it glow, and a lamp the lake above it too.
module translucent_light;
import common.frame;
import common.math;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.emissive.light_grid;
import lighting.surface_lighting;
import material.entity_effects;

static const float TRANSMITTED_SHARE = 0.5;
// How much of the light from any direction shows on something round. A ball would take half of that on average, but
// smoke and mist also scatter it around within.
static const float PARTICLE_SHARE = 0.5;

// Whether a surface is of water that scatters the sun's light towards the camera from all along the way through it.
// A shadow then has no outline on that surface: it dims the water by as much of the way as it covers.
public bool takesSunInDepth(Surface surface)
{
    return frame.has(Feature::TranslucentLight) && surface.translucentBlock == TranslucentBlock::Water
        && frame.cameraMedium != Medium::Water;
}

// Out of the block. Water's is the same from within it, as it has only one surface.
public float3 lightNormalOf(Surface surface)
{
    return surface.translucentBlock == TranslucentBlock::WaterInside
        ? -surface.geometricNormal
        : surface.geometricNormal;
}

// How much of the light from behind a surface shows on it, compared to light from the front. Particles are no blocks.
public float transmittedShareOf(Surface surface)
{
    bool isOpen = surface.translucentBlock != TranslucentBlock::None
        && surface.translucentBlock != TranslucentBlock::TintedGlass;
    return isOpen ? TRANSMITTED_SHARE : 0;
}

// How much of the light from a direction shows on a surface with this normal, whichever side of it that is on.
public float shareFrom(Surface surface, float3 normal, float3 direction)
{
    if (surface.foliage == Foliage::Particle)
        return PARTICLE_SHARE;
    float cosLight = dot(normal, direction);
    return cosLight >= 0 ? cosLight : -cosLight * transmittedShareOf(surface);
}

// See sourcelessShare. Vanilla doesn't shade particles by the way that they face.
float sourcelessShareOn(Surface surface, float3 normal)
{
    return surface.translucentBlock == TranslucentBlock::None ? 1 : sourcelessShare(normal);
}

// The light on translucent surfaces.
public interface ILayerLight
{
    // In alpha is how much of it has the sun's in it already. `normal` may have the waves.
    float4 on(Surface surface, float3 normal);
};

// Vanilla's, for what no ray has looked at. The sun is wherever the sky reaches.
public struct VanillaLayerLight : ILayerLight
{
    public __init() {}

    public float4 on(Surface surface, float3 normal)
    {
        float3 light = ambientIllumination(normal, surface.skyLight)
            + minLight(surface.skyLight) * sourcelessShareOn(surface, normal) + blockIllumination(surface.blockLight)
            + transmittedShareOf(surface) * ambientIllumination(-normal, surface.skyLight);
        if (!takesSunInDepth(surface))
            return float4(light, 0);
        return float4(light + directRadiance() * directCosine(normal) * surface.skyLight, 1);
    }
};

// All light on a surface that has this much from around it, with its own and that of night vision.
public float3 lightWithOwn(Surface surface, float3 normal, float3 light)
{
    float ownLight = surface.translucentBlock == TranslucentBlock::None ? ownLightOf(surface) : 0;
    return light * (1 - ownLight) + pow2(ownLight)
        + nightVisionLift(surface.skyLight) * sourcelessShareOn(surface, normal);
}

// Light over pi on the surface from a point of an emitter, on whichever side that is.
public float3 emitterLightThrough(Surface surface, Emitter emitter, float3 point)
{
    return emitter.radianceAt(surface.position, point)
        * shareFrom(surface, lightNormalOf(surface), directionOrZero(point - surface.position));
}

// The light in the player's hand moves too fast for the denoiser, and shades next to nothing that the player sees, so
// it goes without a ray.
public float3 heldLightThrough(Surface surface)
{
    if (!hasHeldLight())
        return 0;

    Emitter emitter = heldEmitter();
    return emitterLightThrough(surface, emitter, emitter.position);
}
