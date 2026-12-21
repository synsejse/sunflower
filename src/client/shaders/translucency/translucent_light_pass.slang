// Finds the light of lamps and other surfaces on water, glass, ice and the like for the radiance cache, on one of
// several pixels, and the sun's inside of water. translucency_pass.slang blends its cells into an even light, so that
// nothing here needs a denoiser.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.radiance_cache.light_path;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import sky.atmosphere;
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.view_path;
import translucency.water_glass;

// Target.TRANSLUCENT_ADD, with the G-buffer's layer flag or single water hit.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;

static const uint RANDOM_STREAM = 8;
// The back gets one ray, as it contributes half as much (transmittedShareOf).
static const uint FRONT_RAYS = 2;
static const uint GRID_CANDIDATES = 8;
static const uint ENTITY_CANDIDATES = 2;
static const uint NO_LAYER = MAX_LAYERS;
// Keeps a ray to the sun off the ground behind the water that it starts in.
static const float WATER_END_GAP = 0.03;

struct TranslucentTarget : ILightTarget
{
    Surface surface;

    property float3 position
    {
        get { return surface.position; }
    }

    // See heldLightThrough.
    property bool takesHeldLight
    {
        get { return false; }
    }

    float importanceOf(Emitter emitter, float3 point)
    {
        return luminance(emitterLightThrough(surface, emitter, point));
    }
};

// Any one of the translucent blocks along a camera ray, NO_LAYER if there is none. Particles and what is held have no
// cells.
uint pickLayer(LayerStack layers, inout Random random, out uint count)
{
    uint picked = NO_LAYER;
    count = 0;
    for (uint i = 0; i < layers.count; i++)
    {
        SceneHit hit = layers.hits[i];
        if (hit.translucentBlock() == TranslucentBlock::None)
            continue;

        count++;
        if (random.next() * count < 1)
            picked = i;
    }
    return picked;
}

float3 emitterLight(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout Random random)
{
    float coverage = lightGridCoverage(surface.position);
    float3 vanilla = blockIllumination(surface.blockLight) * (1 - coverage);
    if (!frame.has(Feature::EmissiveLights))
        return vanilla;

    TranslucentTarget target = { surface };
    Selection selection = drawEmitters(target, GRID_CANDIDATES, ENTITY_CANDIDATES, random);
    Emitter emitter;
    if (selection.weight() <= 0 || !emitterOf(selection.key, emitter))
        return vanilla;

    float3 point = emitter.samplePoint(selection.point);
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), selection.key, emitter, point);
    return vanilla + tint * emitterLightThrough(surface, emitter, point) * selection.weight() * coverage;
}

// The sun's light on a random point of the camera's way through water, which goes on for `length` in `direction`. In
// their cell these add up to how much of that way is in the sun, see takesSunInDepth.
float3 sunInWater(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float3 direction, float length,
                  inout Random random)
{
    float depth = min(waterDepthAt(random.next(), length), max(length - WATER_END_GAP, 0));
    float2 onDisc = concentricDisc(random.next2()) * frame.sunRadius;
    float3 toLight = normalize(mul(basisAround(frame.lightDirection), float3(onDisc, 1)));
    float3 tint = sunTintInWater(query, surface.position + direction * depth, toLight, surface.skyLight);
    return directRadiance() * celestialShare(tint);
}

// Two cosine-weighted rays on the front and one behind, proportional to what passes through the surface.
// Only one path needs to light the surfaces it hits again. The others reuse that work as diffuse GI does.
float3 bouncedLight(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout Random random)
{
    float3 normal = lightNormalOf(surface);
    float transmitted = transmittedShareOf(surface);
    uint rays = FRONT_RAYS + (transmitted > 0 ? 1 : 0);
    uint refresh = uint(random.next() * rays);
    float3 bounced = 0;
    for (uint i = 0; i < rays; i++)
    {
        float3 direction = sampleCosine(i < FRONT_RAYS ? normal : -normal, random.next2());
        float3 arriving = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random,
            i == refresh ? LightPath::Refresh : LightPath::Reuse);
        bounced += arriving * (i < FRONT_RAYS ? 1.0 / FRONT_RAYS : transmitted);
    }
    return bounced + minLight(surface.skyLight);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 block : SV_DispatchThreadID)
{
    // Every pixel of the block gets its turn.
    uint spacing = frame.cachePathSpacing;
    uint2 pixel = block * spacing + uint2(spatiotemporalNoise(block, frame.frameIndex) * spacing);
    if (any(pixel >= frame.size))
        return;
    float4 firstLayer = translucentAddImage[pixel];
    if (firstLayer.a == 0)
        return;

    RayQuery<RAY_FLAG_NONE> query;
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    ViewPath path = viewPathOf(pixel);
    LayerStack layers = layersAlong(query, path, firstLayer);
    uint count;
    uint layer = pickLayer(layers, random, count);
    if (layer == NO_LAYER)
        return;

    SceneHit hit = layers.hits[layer];
    float3 direction = path.directionAt(hit.distance);
    Surface surface = layerSurface(hit, direction, firstLayer);
    uint level = levelAt(surface.position);
    CacheCell cell = CacheCell(surface.position, lightNormalOf(surface), level);
    if (!cell.takesSample(surface.position, lightNormalOf(surface), random.next(), count))
        return;

    float3 lamps = emitterLight(query, surface, random);
    float3 sun = 0;
    if (takesSunInDepth(surface))
    {
        float end = layer + 1 < layers.count ? layers.hits[layer + 1].distance : path.distance;
        sun = sunInWater(query, surface, path.directionAt(end), end - hit.distance, random);
    }
    float3 bounced = bouncedLight(query, surface, random);
    uint slot;
    if (cell.reserve(cell.load(), slot))
        cell.add(slot, lamps + sun, luminance(sun), bounced);

    // The cell that takes over here once the camera has come closer or moved away must not be cold by then.
    uint levelBeyond = levelAcross(surface.position, level);
    if (levelBeyond != level)
    {
        CacheCell next = CacheCell(surface.position, lightNormalOf(surface), levelBeyond);
        if (next.reserve(next.load(), slot))
            next.add(slot, lamps + sun, luminance(sun), bounced);
    }

    // What the surface reflects may be out of the camera's sight. This is for the cells there.
    if (frame.has(Feature::SpecularReflections))
    {
        float3 reflected = reflect(direction, surface.geometricNormal);
        lightAlong(query, surface.rayOrigin(reflected), reflected, surface.skyLight, random);
    }
}
