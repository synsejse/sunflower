// Rays that go on through water and glass: some collect all such surfaces on their way, others what is left of the
// light that they follow back to its source.
module translucent_rays;
import common.frame;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import material.entity_effects;
import translucency.water_glass;

public static const uint MAX_LAYERS = 8;

// What light a ray belongs to, as blocks tint each kind differently.
enum LightKind
{
    Sun,
    // The sun's on the way to a point inside water, which its own surface leaves as it is.
    SunInWater,
    Emitter,
    Sky,
};

public float4 layerTexel(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    float4 texel = sampleSurface(hit, surface, direction, footprint);
    texel.rgb = withEntityEffects(surface, texel.rgb);
    // Blurred by the distance, the frame of clear glass would spread over all of it.
    if (surface.translucentBlock == TranslucentBlock::Glass)
        texel.a = min(texel.a, sampleSurface(hit, surface).a);
    return texel;
}

// The nearest translucent surfaces along a ray, from near to far.
public struct LayerStack
{
    public SceneHit hits[MAX_LAYERS];
    public uint count;

    [mutating]
    public void insert(SceneHit hit)
    {
        if (count == MAX_LAYERS && hit.distance >= hits[MAX_LAYERS - 1].distance)
            return;

        uint slot = min(count, MAX_LAYERS - 1);
        while (slot > 0 && hits[slot - 1].distance > hit.distance)
        {
            hits[slot] = hits[slot - 1];
            slot--;
        }
        hits[slot] = hit;
        count = min(count + 1, MAX_LAYERS);
    }
};

struct LayerFilter : IHitFilter
{
    float3 direction;
    RayFootprint footprint;
    float travelled;
    LayerStack layers;
    float waterMaskDistance;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        hit.distance += travelled;
        if (hit.hasFlag(FLAG_WATER_MASK))
        {
            waterMaskDistance = min(waterMaskDistance, hit.distance);
            return false;
        }

        Surface surface = hit.surface(direction);
        float alpha = sampleSurface(hit, surface, direction, footprint).a;
        if (isLayerVisible(surface, alpha, TRANSLUCENT_ALPHA))
            layers.insert(hit);
        return false;
    }
};

// Adds the translucent surfaces between two distances along a camera ray. `travelled` is how far the light has come
// before the ray's origin, and counts towards the distances in `layers`.
public void traceLayers(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, RayFootprint footprint,
                        float start, float end, float travelled, inout LayerStack layers,
                        uint mask = MASK_TRANSLUCENT)
{
    if (end <= start)
        return;

    RayDesc ray = { origin, start, direction, end };
    LayerFilter filter = { direction, footprint, travelled, layers, MAX_DISTANCE };
    traverse(query, ray, RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);

    layers.count = 0;
    for (uint i = 0; i < filter.layers.count; i++)
    {
        SceneHit hit = filter.layers.hits[i];
        if (hit.distance <= filter.waterMaskDistance || !isWater(hit.translucentBlock()))
            layers.hits[layers.count++] = hit;
    }
}

// Multiplies what all blocks on the way leave of a light.
struct TintFilter : IHitFilter
{
    LightKind light;
    float3 direction;
    // Of the surface that the light falls on.
    float skyLight;
    // Foliage closer than this casts no shadow, see foliageShadowGap.
    float foliageGap;
    float3 tint;
    // The nearest of those that tint the sun's light, MAX_DISTANCE without one.
    float tintDistance;
    // See foliageTransmission. 0 tests the alpha of foliage instead, as for sharp shadows and rays of no width.
    float beamWidth = 0;
    // What foliage leaves of the light, which multiplies it after celestialShare.
    float transmission = 1;
    // Ray queries visit entry and exit faces in either order. Average their biome tints independently of depth.
    float waterDepth = 0;
    float4 waterTint = 0;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        bool isTranslucent = hit.isTranslucent();
        // Particles, boat water masks and translucent parts of entities cast no shadow.
        if (isTranslucent && (hit.hasFlag(FLAG_DYNAMIC) || hit.hasFlag(FLAG_WATER_MASK)))
            return false;
        if (isTranslucent && light == LightKind::SunInWater && isWater(hit.translucentBlock()))
            return false;

        // Not worth a shortcut for opaque surfaces: the driver drops what they don't need, and a branch takes longer.
        Surface surface = hit.surface(direction);
        if (surface.foliage != Foliage::None)
        {
            if (hit.distance < foliageGap)
                return false;
            if (beamWidth > 0)
            {
                float open = foliageTransmission(hit, surface, direction, beamWidth);
                transmission *= open;
                // What foliage leaves partly open casts a penumbra like what is opaque.
                if (open < 1)
                    tintDistance = min(tintDistance, hit.distance);
                return transmission < MIN_TRANSMISSION;
            }
        }

        // All of a glass block tints light like its middle, not only where it is connected.
        if (surface.connections != 0 && frame.has(Feature::FancyGlass))
            surface.uv = surface.mapping.uvMiddle;
        float4 texel = sampleSurface(hit, surface);
        if (!isTranslucent)
            return hit.isSolid(texel.a);
        if (surface.isCovered && frame.has(Feature::FancyGlass))
            return false;

        switch (light)
        {
        case LightKind::Sun:
        case LightKind::SunInWater:
            tint *= sunTintOf(surface, texel, skyLight);
            tintDistance = min(tintDistance, hit.distance);
            break;
        case LightKind::Emitter:
            tint *= emitterTintOf(surface, texel);
            break;
        case LightKind::Sky:
            if (isWater(surface.translucentBlock))
            {
                waterDepth += surface.translucentBlock == TranslucentBlock::WaterInside ? hit.distance : -hit.distance;
                waterTint += float4(surface.tint.rgb, 1);
            }
            else
                tint *= emitterTintOf(surface, texel);
            break;
        }
        return false;
    }
};

// The share of light that gets through all blocks between a surface and its source, 0 if any is opaque.
float3 tintAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float distance, uint mask, TintFilter filter)
{
    if (distance <= 0)
        return 1;

    RayDesc ray = { origin, 0, filter.direction, distance };
    SceneHit blocker = traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);
    if (blocker.exists())
        return 0;
    if (filter.waterDepth > 0)
        return filter.tint * skyThroughWater(filter.waterDepth, filter.waterTint.rgb / filter.waterTint.a);
    return filter.tint;
}

// What a ray to the sun, the moon or the End's light has met.
public struct SunRay
{
    // How much of the light gets through, gamma-encoded. celestialShare makes a share of directRadiance of it.
    public float3 tint;
    // To what is opaque or else to the nearest glass, water or foliage, at least MAX_DISTANCE if there is nothing. With
    // a sun of no radius, to the first opaque blocker that the ray accepted, which need not be the nearest one.
    public float blockerDistance;
    // What foliage leaves of the light, in linear light unlike the tint.
    public float transmission = 1;
};

// `flags` may have RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH for those who don't need the distance to what is opaque.
// It adds that flag itself for a sun of no radius, whose sharp shadow never needs the distance.
SunRay sunRayAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint flags, uint mask,
                   float skyLight, float foliageGap, float beamWidth)
{
    if (frame.lightStrength <= 0)
        return { 0, MAX_DISTANCE };
    if (!frame.has(Feature::SunShadows))
        return { 1, MAX_DISTANCE };

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    TintFilter filter = { LightKind::Sun, direction, skyLight, foliageGap, 1, MAX_DISTANCE, beamWidth };
    // Only a soft shadow needs the distance to the nearest blocker for SIGMA.
    if (frame.sunRadius == 0)
        flags |= RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH;
    SceneHit blocker = traverse(query, ray, flags | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);
    if (blocker.exists())
        return { 0, blocker.distance };
    return { filter.tint, filter.tintDistance, filter.transmission };
}

static const uint SUN_MASK = MASK_OPAQUE | MASK_SHADOW_ONLY | MASK_TRANSLUCENT;
static const uint FOLIAGE_SUN_MASK = MASK_FOLIAGE_SHADOW | MASK_TRANSLUCENT;
// The camera is inside of the player's own head, which must not shade it.
static const uint CAMERA_SUN_MASK = MASK_OPAQUE | MASK_TRANSLUCENT;

// Direction to a random point on the disc of the sun, the moon or the End's light, which makes their shadows soft.
public float3 sampleLightDirection(float2 noise)
{
    if (frame.sunRadius <= 0)
        return frame.lightDirection;

    float2 onDisc = concentricDisc(noise) * frame.sunRadius;
    return normalize(mul(basisAround(frame.lightDirection), float3(onDisc, 1)));
}

// Follows light back from a point. `direction` is that of sampleLightDirection, and `skyLight` is that of the surface
// at the point. `beamWidth` is that of foliageTransmission.
public SunRay sunRay(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight,
                     float beamWidth)
{
    return sunRayAlong(query, origin, direction, RAY_FLAG_NONE, SUN_MASK, skyLight, 0, beamWidth);
}

// The same for foliage, seen from foliageSunOrigin.
public SunRay foliageSunRay(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight,
                            float foliageGap, float beamWidth)
{
    return sunRayAlong(query, origin, direction, RAY_FLAG_NONE, FOLIAGE_SUN_MASK, skyLight, foliageGap, beamWidth);
}

// The same from the camera, for the hands, which need only visibility and never the blocker's distance.
public SunRay cameraSunRay(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float skyLight)
{
    return sunRayAlong(query, frame.eye, direction, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH, CAMERA_SUN_MASK,
        skyLight, 0, 0);
}

// The tint alone, from the middle of the light, which takes less time.
public float3 sunTint(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float skyLight)
{
    return sunRayAlong(query, origin, frame.lightDirection, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH, SUN_MASK,
        skyLight, 0, 0).tint;
}

public float3 foliageSunTint(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float skyLight, float foliageGap)
{
    return sunRayAlong(query, origin, frame.lightDirection, RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH, FOLIAGE_SUN_MASK,
        skyLight, foliageGap, 0).tint;
}

// The same for a point inside water. Neither waves nor the water's color count, as translucency_pass.slang lights
// the water with it and not what is in it.
public float3 sunTintInWater(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight)
{
    if (frame.lightStrength <= 0)
        return 0;
    if (!frame.has(Feature::SunShadows))
        return 1;

    TintFilter filter = { LightKind::SunInWater, direction, skyLight, 0, 1, MAX_DISTANCE };
    return tintAlong(query, origin, MAX_DISTANCE, SUN_MASK, filter);
}

// For light of emissive blocks, linear. `mask` is for what is opaque.
public float3 emitterShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance,
                           uint mask)
{
    TintFilter filter = { LightKind::Emitter, direction, 0, 0, 1, MAX_DISTANCE };
    return tintAlong(query, origin, distance, mask | MASK_TRANSLUCENT, filter);
}

// For light of the sky, linear, once a ray has found nothing opaque in its way.
public float3 skyShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction)
{
    TintFilter filter = { LightKind::Sky, direction, 0, 0, 1, MAX_DISTANCE };
    return min(tintAlong(query, origin, MAX_DISTANCE, MASK_TRANSLUCENT, filter), 1);
}
