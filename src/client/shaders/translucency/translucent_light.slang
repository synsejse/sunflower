// How water, glass, ice and the like take light. They scatter it, so some of what falls on one side shows on the
// other: a lamp makes the stained glass before it glow, and the lake above it too. Only water that is seen from the
// air takes the sun's that way, the rest get it at their surface.
module translucent_light;
import common.frame;
import common.math;
import common.noise;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.emissive.light_grid;
import lighting.radiance_cache.radiance_cache;

static const float TRANSMITTED_SHARE = 0.5;

// Whether a surface is of water that scatters the sun's light towards the camera from all along the way through it.
// A shadow then has no outline on that surface: it dims the water by as much of the way as it covers.
public bool takesSunInDepth(Surface surface)
{
    return surface.translucentBlock == TranslucentBlock::Water && frame.cameraMedium != Medium::Water;
}

// Out of the block. Water's is the same from within it, as it has only one surface.
public float3 lightNormalOf(Surface surface)
{
    return surface.translucentBlock == TranslucentBlock::WaterInside
        ? -surface.geometricNormal
        : surface.geometricNormal;
}

// How much of the light from behind a surface shows on it, compared to light from the front.
public float transmittedShareOf(Surface surface)
{
    return surface.translucentBlock == TranslucentBlock::TintedGlass ? 0 : TRANSMITTED_SHARE;
}

// Light over pi on the surface from a point of an emitter, on whichever side that is.
public float3 emitterLightThrough(Surface surface, Emitter emitter, float3 point)
{
    float cosLight = dot(lightNormalOf(surface), directionOrZero(point - surface.position));
    float share = cosLight >= 0 ? cosLight : -cosLight * transmittedShareOf(surface);
    return emitter.radianceAt(surface.position, point) * share;
}

// What a surface gets of all that, if translucent_light_pass.slang has come by. Particles and what is held have no
// cells.
public CachedLight cachedLightThrough(Surface surface, inout Random random)
{
    if (surface.translucentBlock == TranslucentBlock::None || !frame.has(Feature::TranslucentLight))
        return CachedLight.none();

    CachedLight cached = CachePlace(surface.position, lightNormalOf(surface), CellContent::Translucent)
        .loadBlended(random);
    cached.light += heldLightThrough(surface);
    return cached;
}

// The light in the player's hand moves too fast for the radiance cache, and shades next to nothing that the player
// sees, so it goes without a ray.
float3 heldLightThrough(Surface surface)
{
    if (!hasHeldLight())
        return 0;

    Emitter emitter = heldEmitter();
    return emitterLightThrough(surface, emitter, emitter.position);
}
