// Gathers the light that arrives at the camera, for the player's hands (see eye_light.slang): rays all around find
// what the world sends back, one goes to a lamp nearby and one to the sun. A single group of threads does it, each with
// a few rays, and the result follows that of the frames before, so that the hands show no noise.
import common.color;
import common.frame;
import common.math;
import common.noise;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import hand.eye_light;
import hand.hand_settings;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import sky.atmosphere;
import sky.clouds;
import translucency.translucent_rays;

// Its only element, which HandLayerPass keeps from frame to frame.
[[vk::binding(1, 1)]] RWStructuredBuffer<EyeLight> eyeLight;

// As many as the one group that HandLayerPass dispatches has.
static const uint THREADS = 64;
static const uint RAYS_PER_THREAD = 8;
static const uint RAYS = THREADS * RAYS_PER_THREAD;
// What is left of the golden ratio after the 1: steps of it around a circle never line up.
static const float GOLDEN_STEP = 0.61803399;
// How long the light takes to get most of the way to what the rays find. Walking into a shadow takes about as long.
static const float FOLLOW_SECONDS = 0.15;
static const uint LAMP_CANDIDATES = 4;
static const uint ENTITY_CANDIDATES = 2;
static const uint RANDOM_STREAM = 7;

groupshared EyeLight found[THREADS];

// The camera, as far as it decides which lamps matter: light from any side falls on some part of a hand.
struct CameraTarget : ILightTarget
{
    property float3 position
    {
        get { return frame.eye; }
    }

    // heldLightOnHand stands in for it.
    property bool takesHeldLight
    {
        get { return false; }
    }

    float importanceOf(Emitter emitter, float3 point)
    {
        return luminance(emitter.radianceAt(frame.eye, point));
    }
};

// One of RAYS directions that are spread evenly over the sphere. `shift` moves all of them, another way each frame.
float3 directionOf(uint ray, float2 shift)
{
    float height = 1 - 2 * (ray + shift.x) / RAYS;
    float angle = TWO_PI * frac(ray * GOLDEN_STEP + shift.y);
    return float3(sqrt(saturate(1 - height * height)) * float2(cos(angle), sin(angle)), height);
}

// What the world sends to the camera from a direction. Not the glow of lamps, which lampLight finds.
float3 radianceFrom(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, inout Random random)
{
    // Not the player's own body, which the camera is inside of.
    SceneHit hit = trace(query, frame.eye, direction, MASK_OPAQUE, RayFootprint.cone(DIFFUSE_SPREAD));
    if (!hit.exists())
        return skyLightAlong(query, frame.eye, direction, frame.cameraSkyLight);

    Reflector reflector = Reflector(hit, direction, DIFFUSE_SPREAD, 0);
    CachedLight cached = reflector.cachedLight();
    float3 light = cached.isWarm()
        ? reflector.cachedRadiance(cached.total())
        : reflector.radiance(reflector.directLight(query, random) + reflector.standInIndirectLight());
    return clampRadiance(throughHaze(light, direction, hit.distance));
}

// Adds the light of one lamp, drawn among those nearby by how bright each is here.
void addLamp(inout RayQuery<RAY_FLAG_NONE> query, inout Random random, inout EyeLight light)
{
    CameraTarget target = {};
    Selection selection = drawEmitters(target, LAMP_CANDIDATES, ENTITY_CANDIDATES, random);
    Emitter emitter;
    if (selection.weight() <= 0 || !emitterOf(selection.key, emitter))
        return;

    float3 point = emitter.samplePoint(selection.point);
    float3 tint = emitterTint(query, frame.eye, selection.key, emitter, point, true);
    float3 arriving = tint * emitter.radianceAt(frame.eye, point) * selection.weight() * lightGridCoverage(frame.eye);
    light.addSmall(normalize(point - frame.eye), arriving / THREADS);
}

// The share of the sun's light that gets to the camera from one point of its disc.
float3 sunShare(inout RayQuery<RAY_FLAG_NONE> query, float2 noise)
{
    float3 direction = frame.lightDirection;
    if (frame.sunRadius > 0)
    {
        float2 offset = concentricDisc(noise) * frame.sunRadius;
        direction = normalize(mul(basisAround(frame.lightDirection), float3(offset, 1)));
    }
    SunRay ray = sunRay(query, frame.eye, direction, frame.cameraSkyLight, true);
    return celestialShare(ray.tint) * cloudShadow(frame.eye);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 thread : SV_GroupThreadID, uint index : SV_GroupIndex)
{
    // The same for all threads.
    Random frameRandom = Random(0, frame.frameIndex, RANDOM_STREAM);
    float2 shift = frameRandom.next2();
    Random random = Random(thread + 1, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;

    EyeLight light = EyeLight();
    if (frame.has(Feature::DiffuseGi))
    {
        for (uint i = 0; i < RAYS_PER_THREAD; i++)
        {
            float3 direction = directionOf(index * RAYS_PER_THREAD + i, shift);
            light.add(direction, radianceFrom(query, direction, random), 4 * PI / RAYS);
        }
    }
    if (frame.has(Feature::EmissiveLights))
        addLamp(query, random, light);
    light.sun.rgb = sunShare(query, spatiotemporalNoise(thread, frame.frameIndex)) / THREADS;

    found[index] = light;
    GroupMemoryBarrierWithGroupSync();
    if (index != 0)
        return;

    EyeLight sum = found[0];
    for (uint i = 1; i < THREADS; i++)
        sum.add(found[i]);

    if (hand.secondsPassed < 0)
        eyeLight[0] = sum;
    else
        eyeLight[0] = eyeLight[0].towards(sum, 1 - exp(-hand.secondsPassed / FOLLOW_SECONDS));
}
