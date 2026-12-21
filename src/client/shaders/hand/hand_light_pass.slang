// Gathers the light that arrives at the camera for the player's hands (see eye_light.slang). One group of threads
// samples the world, nearby lamps and the sun. Its bounce rays also fill the radiance cache out of view.
import common.color;
import common.frame;
import common.math;
import common.noise;
import hand.eye_light;
import hand.hand_settings;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.radiance_cache.light_path;
import sky.atmosphere;
import sky.clouds;
import translucency.translucent_rays;

// Its only element, which HandLayerPass keeps from frame to frame.
[[vk::binding(1, 1)]] RWStructuredBuffer<EyeLight> eyeLight;

// One workgroup, as in HandLayerPass.LIGHT_THREADS_PER_SIDE.
static const uint GROUP_SIDE = 8;
static const uint THREADS = GROUP_SIDE * GROUP_SIDE;
static const uint RAYS_PER_THREAD = 8;
static const uint RAYS = THREADS * RAYS_PER_THREAD;
// What is left of the golden ratio after the 1: steps of it around a circle never line up.
static const float GOLDEN_STEP = 0.61803399;
// How long the light takes to get most of the way to what the rays find. Walking into a shadow takes about as long.
static const float FOLLOW_SECONDS = 0.15;
static const uint LAMP_CANDIDATES = 4;
static const uint ENTITY_CANDIDATES = 2;
static const uint RANDOM_STREAM = 7;

// Combine pairs first so the two sets of harmonics fit in 16 KiB of shared memory.
static const uint PAIRS = THREADS / 2;
groupshared EyeLight found[PAIRS];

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

// A spherical Fibonacci grid in world space. Rotating it between frames would let a small gap in the foliage
// light up a whole hand whenever a ray happens to pass through it.
float3 directionOf(uint ray)
{
    float height = 1 - 2 * (ray + 0.5) / RAYS;
    float angle = TWO_PI * frac(ray * GOLDEN_STEP);
    return float3(sqrt(saturate(1 - height * height)) * float2(cos(angle), sin(angle)), height);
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
    light.addSmall(directionOrZero(point - frame.eye), arriving / THREADS);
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
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 thread : SV_GroupThreadID, uint index : SV_GroupIndex)
{
    Random random = Random(thread + 1, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;

    EyeLight light = EyeLight();
    if (frame.has(Feature::DiffuseGi | Feature::SpecularReflections))
    {
        for (uint i = 0; i < RAYS_PER_THREAD; i++)
        {
            float3 direction = directionOf(index * RAYS_PER_THREAD + i);
            float3 incoming = lightAlong(query, frame.eye, direction, frame.cameraSkyLight, random);
            light.add(direction, incoming, 4 * PI / RAYS);
        }
    }
    if (frame.has(Feature::EmissiveLights))
        addLamp(query, random, light);
    light.sun.rgb = sunShare(query, (float2(thread) + 0.5) / GROUP_SIDE) / THREADS;

    if (index >= PAIRS)
        found[index - PAIRS] = light;
    GroupMemoryBarrierWithGroupSync();
    if (index < PAIRS)
        found[index].add(light);
    GroupMemoryBarrierWithGroupSync();
    if (index != 0)
        return;

    EyeLight sum = found[0];
    for (uint i = 1; i < PAIRS; i++)
        sum.add(found[i]);

    if (hand.secondsPassed < 0)
        eyeLight[0] = sum;
    else
        eyeLight[0] = eyeLight[0].towards(sum, 1 - exp(-hand.secondsPassed / FOLLOW_SECONDS));
}
