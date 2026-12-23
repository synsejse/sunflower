// Finds the light of lamps and other surfaces on water, glass, ice and the like for the radiance cache, on one of
// several pixels, and the sun's inside of water. translucency_pass.slang blends its cells into an even light, so that
// nothing here needs a denoiser.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.indirect.light_path;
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
uint pickLayer(LayerStack layers, inout Random random)
{
    uint picked = NO_LAYER;
    uint count = 0;
    for (uint i = 0; i < layers.count; i++)
    {
        if (layers.hits[i].translucentBlock() == TranslucentBlock::None)
            continue;

        count++;
        if (random.next() * count < 1)
            picked = i;
    }
    return picked;
}

float3 emitterLight(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout Random random)
{
    if (!frame.has(Feature::EmissiveLights))
        return 0;

    TranslucentTarget target = { surface };
    Selection selection = drawEmitters(target, GRID_CANDIDATES, ENTITY_CANDIDATES, random);
    Emitter emitter;
    if (selection.weight() <= 0 || !emitterOf(selection.key, emitter))
        return 0;

    float3 point = emitter.samplePoint(selection.point);
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), selection.key, emitter, point);
    return tint * emitterLightThrough(surface, emitter, point) * selection.weight()
        * lightGridCoverage(surface.position);
}

// The sun's light on a random point of the camera's way through water, which goes on for `length` in `direction`. In
// their cell these add up to how much of that way is in the sun, see takesSunInDepth.
float3 sunInWater(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float3 direction, float length,
                  inout Random random)
{
    float depth = min(waterDepthAt(random.next(), length), max(length - WATER_END_GAP, 0));
    float3 toLight = sampleLightDirection(random.next2());
    return directRadiance() * directCosine(surface.geometricNormal)
        * sunShare(query, surface.position + direction * depth, toLight);
}

// Finds the light that comes by way of other surfaces, along a ray in front or behind, as some of that shines through.
void followBounce(inout RayQuery<RAY_FLAG_NONE> query, inout CachePath path, Surface surface, inout Random random)
{
    float transmitted = transmittedShareOf(surface);
    float3 side = lightNormalOf(surface) * (random.next() * (1 + transmitted) < 1 ? 1 : -1);
    float3 direction = sampleCosine(side, random.next2());
    path.carry(1 + transmitted);
    followForCache(query, path, surface.rayOrigin(direction), direction, surface.skyLight, random);
}

// Leaves the light on one surface in the cache. `depth` is how far the way from the camera goes on behind it, in this
// direction.
void lightLayer(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float3 direction, float depth,
                inout Random random)
{
    float3 light = unsampledLight(surface.position, surface.skyLight, surface.blockLight)
        + emitterLight(query, surface, random);
    if (takesSunInDepth(surface))
        light += sunInWater(query, surface, direction, depth, random);

    CachePath path = CachePath();
    path.meet(CachePlace(surface.position, lightNormalOf(surface), CellContent::Translucent), light, 1, random);
    followBounce(query, path, surface, random);
}

// How far the way goes on behind a layer, to the next one or to its end.
float depthBehind(LayerStack layers, uint layer, float end)
{
    return (layer + 1 < layers.count ? layers.hits[layer + 1].distance : end) - layers.hits[layer].distance;
}

// The same for what a surface reflects, which may be out of the camera's sight: half the time a block of glass or the
// like on the way, otherwise the surface behind. Water would take 1 ms where it fills the picture, and look the same.
void lightReflection(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float3 direction, inout LayerStack layers,
                     inout Random random)
{
    float3 reflected = reflect(direction, surface.geometricNormal);
    float3 origin = surface.rayOrigin(reflected);
    if (random.next() < 0.5)
    {
        bool clearBehind;
        RayFootprint footprint = RayFootprint.cone(reflected, frame.pixelSpread);
        SceneHit end = traceBeyondTurn(query, origin, reflected, footprint, clearBehind, MASK_SHADOW_ONLY);
        layers.count = 0;
        if (!clearBehind)
            traceLayers(query, origin, reflected, footprint, TURN_BIAS, end.distance, 0, layers);
        uint layer = pickLayer(layers, random);
        if (layer != NO_LAYER && !isWater(layers.hits[layer].translucentBlock()))
        {
            lightLayer(query, layers.hits[layer].surface(reflected), reflected,
                depthBehind(layers, layer, end.distance), random);
            return;
        }
    }

    CachePath path = CachePath();
    followForCache(query, path, origin, reflected, surface.skyLight, random);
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
    ViewPath viewPath = viewPathOf(pixel);
    LayerStack layers = layersAlong(query, viewPath, cameraFootprint(pixel), firstLayer);
    uint layer = pickLayer(layers, random);
    if (layer == NO_LAYER)
        return;

    SceneHit hit = layers.hits[layer];
    float3 direction = viewPath.directionAt(hit.distance);
    Surface surface = layerSurface(hit, direction, firstLayer);
    float depth = depthBehind(layers, layer, viewPath.distance);
    lightLayer(query, surface, viewPath.directionAt(hit.distance + depth), depth, random);
    if (frame.has(Feature::SpecularReflections))
        lightReflection(query, surface, direction, layers, random);
}
