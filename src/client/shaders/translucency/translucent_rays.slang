// Rays that go on through water and glass: some collect all such surfaces on their way, others what is left of the
// light that they follow back to its source.
module translucent_rays;
import air.weather;
import common.frame;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import material.entity_effects;
import material.surface_material;
import sky.clouds;
import translucency.water_glass;

public static const uint MAX_LAYERS = 8;
static const float MIN_ADDED_ALPHA = 0.004;
// Of a bolt of lightning, next to vanilla's gray. Enough to bloom.
static const float BOLT_BRIGHTNESS = 5;

public float4 layerTexel(SceneHit hit, Surface surface, float3 direction, RayFootprint footprint)
{
    float4 texel = sampleSurface(hit, surface, direction, footprint);
    if (hit.hasFlag(FLAG_WATER_DROP))
        return waterDrop(surface, texel.a);
    texel.rgb = withEntityEffects(surface, texel.rgb);
    if (hit.hasFlag(FLAG_LIGHTNING))
        texel.rgb *= BOLT_BRIGHTNESS;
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

// How much water there is behind a layer on a ray that ends at `end`, if the layer is of water. That hides what is
// behind it as if it reached all the way to there. Only something in the water splits it in two, so that it isn't
// hidden by the water behind it.
public float waterBehind(LayerStack layers, uint layer, float end)
{
    if (layer + 1 < layers.count && !isWater(layers.hits[layer + 1].translucentBlock()))
        end = layers.hits[layer + 1].distance;
    return end - layers.hits[layer].distance;
}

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
        // Flames and beams end camera rays. As a layer, such a surface could lie in front of itself by rounding.
        if (!hit.isTranslucent())
            return false;

        Surface surface = hit.surface(direction);
        float alpha = sampleSurface(hit, surface, direction, footprint).a;
        // The rays of a dying dragon fade out completely, as does lightning.
        if (isLayerVisible(surface, alpha, hit.hasFlag(FLAG_ADDITIVE) ? MIN_ADDED_ALPHA : TRANSLUCENT_ALPHA))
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

// Leaves caustics out, which is right on average and has no noise.
static const float NO_CAUSTICS = -1;
// How much clearer sunbeams in water are than the light that waves bundle makes them. Most of it evens out along the
// view.
static const float BEAM_CONTRAST = 2;

// Whether a surface is a flame of terrain, which gives light and casts no shadow. Those of entities are FLAG_SHADOWLESS.
bool isFlame(SceneHit hit, Surface surface)
{
    switch (loadMaterial(geometryRecords[hit.record], hit.triangle))
    {
    case SurfaceMaterial::Fire:
    case SurfaceMaterial::SoulFire:
        return true;
    case SurfaceMaterial::Campfire:
    case SurfaceMaterial::SoulCampfire:
        // The flames stand diagonally on the logs.
        return all(abs(surface.geometricNormal.xz) > 0.5);
    default:
        return false;
    }
}

// Multiplies what all blocks on the way leave of a light, linear.
struct TintFilter : IHitFilter
{
    float3 direction;
    // See foliageTransmission. 0 tests the alpha of foliage instead, as for sharp shadows and rays of no width.
    float beamWidth;
    // That of causticsAt, or NO_CAUSTICS.
    float causticsFootprint;
    float causticsContrast;
    float3 tint = 1;
    // The nearest of what tints it, MAX_DISTANCE without anything.
    float tintDistance = MAX_DISTANCE;
    // Ray queries visit entry and exit faces in either order. Average their biome tints independently of depth.
    float waterDepth = 0;
    float4 waterTint = 0;

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        if (hit.hasFlag(FLAG_SHADOWLESS))
            return false;

        // Not worth a shortcut for opaque surfaces: the driver drops what they don't need, and a branch takes longer.
        Surface surface = hit.surface(direction);
        if (surface.foliage != Foliage::None && beamWidth > 0)
        {
            float open = foliageTransmission(hit, surface, direction, beamWidth);
            tint *= lerp(shareBehind(surface.foliage), 1, open);
            // What foliage leaves partly open casts a penumbra like what is opaque.
            if (open < 1)
                tintDistance = min(tintDistance, hit.distance);
            return all(tint < MIN_TRANSMISSION);
        }
        if (isWater(surface.translucentBlock))
        {
            // More water falls in here, so the light has further to go through it.
            if (surface.isCovered)
                return false;
            bool leaves = surface.translucentBlock == TranslucentBlock::WaterInside;
            waterDepth += leaves ? hit.distance : -hit.distance;
            waterTint += float4(surface.tint.rgb, 1);
            if (leaves && causticsFootprint >= 0)
            {
                float caustics = causticsAt(surface.position, hit.distance, causticsFootprint);
                tint *= max(lerp(1, caustics, causticsContrast), 0);
            }
            tintDistance = min(tintDistance, hit.distance);
            return false;
        }

        // All of a glass block tints light like its middle, not only where it is connected.
        if (surface.connections != 0 && frame.has(Feature::FancyGlass))
            surface.uv = surface.mapping.uvMiddle;
        float4 texel = sampleSurface(hit, surface);
        if (!hit.isTranslucent())
            return hit.isSolid(texel.a) && !isFlame(hit, surface);
        if (surface.isCovered && frame.has(Feature::FancyGlass))
            return false;

        tint *= transmittanceOf(surface, texel);
        tintDistance = min(tintDistance, hit.distance);
        return all(tint == 0);
    }

    float3 share()
    {
        return waterDepth > 0 ? tint * waterTransmittance(waterDepth, waterTint.rgb / waterTint.a) : tint;
    }
};

// The share of light that gets through all blocks on a way back to its source, linear. 0 if any is opaque.
// `beamWidth` is that of TintFilter. Only rays with one see caustics, all of their detail: whoever takes rays that wide
// starts them all over the beam.
public float3 lightShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float distance,
                         uint mask, float beamWidth = 0)
{
    if (distance <= 0)
        return 1;

    RayDesc ray = { origin, 0, direction, distance };
    TintFilter filter = { direction, beamWidth, beamWidth > 0 ? 0 : NO_CAUSTICS, BEAM_CONTRAST };
    SceneHit blocker = traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES, mask, filter);
    // A ray to a lamp in water goes in, but not out again.
    if (filter.waterDepth < 0 && distance < MAX_DISTANCE)
        filter.waterDepth += distance;
    return blocker.exists() ? 0 : filter.share();
}

public static const uint SUN_MASK = MASK_SOLID | MASK_TRANSLUCENT;
// The camera is inside of the player's own head, which must not shade it.
public static const uint CAMERA_SUN_MASK = MASK_OPAQUE | MASK_TRANSLUCENT;

// Direction to a random point on the disc of the sun, the moon or the End's light, which makes their shadows soft.
public float3 sampleLightDirection(float2 noise)
{
    if (frame.sunRadius <= 0)
        return frame.lightDirection;

    float2 onDisc = concentricDisc(noise) * frame.sunRadius;
    return normalize(mul(basisAround(frame.lightDirection), float3(onDisc, 1)));
}

// How much of directRadiance gets to a point past clouds and blocks, in a direction from sampleLightDirection or from
// the middle of the light.
public float3 sunShare(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, uint mask = SUN_MASK,
                       float beamWidth = 0)
{
    if (frame.lightStrength <= 0)
        return 0;

    float throughClouds = cloudShadow(origin);
    if (!frame.has(Feature::SunShadows))
        return throughClouds;
    return throughClouds * lightShare(query, origin, direction, MAX_DISTANCE, mask, beamWidth);
}

public struct SunRay
{
    // That of sunShare.
    public float3 share;
    // To what is opaque or else to the nearest glass, water or foliage, at least MAX_DISTANCE if there is nothing. With
    // a sun of no radius, to the first opaque blocker that the ray accepted, which need not be the nearest one.
    public float blockerDistance;
};

// The same with the distance that a soft shadow depends on, for a pixel that is `footprint` blocks wide at the origin.
// A soft shadow covers all of it, through which foliage lets the open share of the light. A sharp one tests alpha.
// Without `needsDistance`, the first blocker that the ray finds will do.
public SunRay sunRay(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float footprint,
                     bool needsDistance = true)
{
    if (frame.lightStrength <= 0)
        return { 0, MAX_DISTANCE };

    float throughClouds = cloudShadow(origin);
    if (!frame.has(Feature::SunShadows))
        return { throughClouds, MAX_DISTANCE };

    RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
    TintFilter filter = { direction, frame.sunRadius > 0 ? footprint : 0, footprint, 1 };
    uint flags = RAY_FLAG_CULL_BACK_FACING_TRIANGLES;
    if (!needsDistance || frame.sunRadius == 0)
        flags |= RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH;
    SceneHit blocker = traverse(query, ray, flags, SUN_MASK, filter);
    if (blocker.exists())
        return { 0, blocker.distance };
    return { throughClouds * filter.share(), filter.tintDistance };
}
