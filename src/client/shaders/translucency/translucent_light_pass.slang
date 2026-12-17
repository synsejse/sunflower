// Finds the light of lamps and other surfaces on water, glass, ice and the like for the radiance cache, on one of
// several pixels. translucency_pass.slang blends its cells into an even light, so that nothing here needs a denoiser.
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
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.view_path;

static const uint RANDOM_STREAM = 8;
// Pixels in each direction for one layer, as in ScreenPass.Shader.
static const uint BLOCK_SIZE = 5;
// How many samples a cell should get each frame. Up close it covers far more pixels.
static const float CELL_SAMPLES = 16;
static const uint GRID_CANDIDATES = 8;
static const uint ENTITY_CANDIDATES = 2;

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

// Any one of the translucent blocks along a camera ray. Particles and what is held have no cells.
SceneHit pickLayer(LayerStack layers, inout Random random)
{
    SceneHit picked = SceneHit.none();
    uint count = 0;
    for (uint i = 0; i < layers.count; i++)
    {
        SceneHit hit = layers.hits[i];
        if (hit.translucentBlock() == TranslucentBlock::None || hit.hasFlag(FLAG_HAND))
            continue;

        count++;
        if (random.next() * count < 1)
            picked = hit;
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

// What comes by way of other surfaces and from the sky, from a random direction on either side.
float3 bouncedLight(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout Random random)
{
    float sides = 1 + transmittedShareOf(surface);
    float3 normal = lightNormalOf(surface) * (random.next() * sides < 1 ? 1 : -1);
    float3 direction = sampleCosine(normal, random.next2());
    return lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random) * sides
        + minLight(surface.skyLight);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 block : SV_DispatchThreadID)
{
    // Every pixel of the block gets its turn.
    uint2 pixel = block * BLOCK_SIZE + uint2(spatiotemporalNoise(block, frame.frameIndex) * BLOCK_SIZE);
    if (any(pixel >= frame.size))
        return;

    RayQuery<RAY_FLAG_NONE> query;
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    ViewPath path = viewPathOf(pixel);
    SceneHit hit = pickLayer(layersAlong(query, path), random);
    if (!hit.exists())
        return;

    float3 direction = path.directionAt(hit.distance);
    Surface surface = hit.surface(direction);
    CacheCell cell = CacheCell(surface.position, lightNormalOf(surface));
    if (random.next() * cell.pixels(hit.distance) > CELL_SAMPLES * BLOCK_SIZE * BLOCK_SIZE)
        return;

    float3 lamps = emitterLight(query, surface, random);
    cell.add(cell.load(), lamps, 0, bouncedLight(query, surface, random));

    // What the surface reflects may be out of the camera's sight. This is for the cells there.
    if (frame.has(Feature::SpecularReflections))
    {
        float3 reflected = reflect(direction, surface.geometricNormal);
        lightAlong(query, surface.rayOrigin(reflected), reflected, surface.skyLight, random);
    }
}
