// Finds the light on the water, glass, ice, smoke or the like that shows most in each square of pixels: that of lamps,
// that which comes by way of other surfaces, and the sun's inside of water. FrameDenoisers makes it smooth for
// translucency_pass.slang, and mirror_light_pass.slang finds the light on what the same layer mirrors.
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
import lighting.surface_lighting;
import material.portals;
import sky.atmosphere;
import translucency.layer_light;
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.view_path;
import translucency.water_glass;

// Target.TRANSLUCENT_ADD, with the G-buffer's layer flag or single water hit.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
// Target.LAYER_LIGHT and the images that say what it lies on.
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> lightOutput;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalOutput;
[[vk::binding(8, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;
[[vk::binding(9, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionOutput;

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

// The layer that hides or mirrors the most, NO_LAYER if there is none that takes light.
uint mostVisibleLayer(LayerStack layers, ViewPath path, RayFootprint footprint)
{
    uint found = NO_LAYER;
    float mostShown = 0;
    float transmittance = 1;
    for (uint i = 0; i < layers.count; i++)
    {
        SceneHit hit = layers.hits[i];
        float3 direction = path.directionAt(hit.distance);
        Surface surface = hit.surface(direction);
        if (hit.hasFlag(FLAG_UNLIT) || isNetherPortal(hit, surface))
            continue;

        LayerMaterial material = layerMaterial(surface, layerTexel(hit, surface, direction, footprint), direction,
            hit.distance, waterBehind(layers, i, path.distance), path.groundHeight);
        float shown = transmittance * material.shownShare();
        transmittance -= shown;
        if (shown > mostShown)
        {
            mostShown = shown;
            found = i;
        }
    }
    return found;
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

// The sun's light on a random point of the camera's way through water, which goes on for `length` in `direction`. On
// average that is how much of the way is in the sun, see takesSunInDepth.
float3 sunInWater(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float3 direction, float length,
                  inout Random random)
{
    float depth = min(waterDepthAt(random.next(), length), max(length - WATER_END_GAP, 0));
    float3 toLight = sampleLightDirection(random.next2());
    return directRadiance() * directCosine(surface.geometricNormal)
        * sunShare(query, surface.position + direction * depth, toLight, Medium::Water);
}

// The light that comes by way of other surfaces and from the sky, in front or behind, as some of that shines through.
Bounce indirectLight(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, uint2 texel, inout Random random)
{
    float2 noise = spatiotemporalNoise(texel + INDIRECT_NOISE_OFFSET, frame.frameIndex);
    if (surface.foliage == Foliage::Particle)
    {
        float3 direction = sampleSphere(noise);
        return lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random);
    }

    float transmitted = transmittedShareOf(surface);
    float3 side = lightNormalOf(surface) * (random.next() * (1 + transmitted) < 1 ? 1 : -1);
    float3 direction = sampleCosine(side, noise);
    Bounce bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random);
    bounce.radiance *= 1 + transmitted;
    return bounce;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    uint2 pixel = pixelOfLight(texel);
    if (any(pixel >= frame.size))
        return;

    lightOutput[texel] = 0;
    normalOutput[texel] = 0;
    depthOutput[texel] = SKY_VIEW_Z;
    motionOutput[texel] = 0;
    float4 firstLayer = translucentAddImage[pixel];
    if (firstLayer.a == 0)
        return;

    RayQuery<RAY_FLAG_NONE> query;
    ViewPath viewPath = viewPathOf(pixel);
    RayFootprint footprint = cameraFootprint(pixel);
    LayerStack layers = layersAlong(query, viewPath, footprint, firstLayer);
    uint layer = mostVisibleLayer(layers, viewPath, footprint);
    if (layer == NO_LAYER)
        return;

    SceneHit hit = layers.hits[layer];
    Surface surface = layerSurface(hit, viewPath.directionAt(hit.distance), firstLayer);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float3 light = unsampledLight(surface.position, surface.normal, surface.skyLight, surface.blockLight)
        + emitterLight(query, surface, random);
    if (takesSunInDepth(surface))
    {
        float depth = waterBehind(layers, layer, viewPath.distance);
        light += sunInWater(query, surface, viewPath.directionAt(hit.distance + depth), depth, random);
    }
    Bounce bounce = indirectLight(query, surface, texel, random);

    float3 previous = loadPrevPosition(geometryRecords[hit.record], hit.triangle, hit.barycentrics,
        surface.position, frame.cameraDelta);
    lightOutput[texel] = float4(denoisableLight(light + bounce.radiance), bounce.distance);
    normalOutput[texel] = float4(surface.geometricNormal, surface.translucentBlock == TranslucentBlock::None
        ? NO_MIRROR
        : takesSunInDepth(surface) ? MIRROR_WITH_SUN : MIRROR);
    depthOutput[texel] = viewDepth(surface.position);
    motionOutput[texel] = motionBetween(surface.position, previous);
}
