// Gathers the light that arrives at the camera for the player's hands (see eye_light.slang). Several groups
// samples the world, nearby lamps and the sun. Its bounce rays also fill the radiance cache out of view.
import common.color;
import common.frame;
import common.math;
import common.noise;
import hand.eye_light;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.radiance_cache.light_path;
import sky.atmosphere;
import sky.clouds;
import translucency.translucent_rays;

[[vk::binding(0, 1)]] RWStructuredBuffer<EyeLight> eyeLight;

// As in HandLayerPass.LIGHT_THREADS_PER_SIDE.
static const uint GROUP_SIDE = 8;
static const uint THREADS = GROUP_SIDE * GROUP_SIDE;
static const uint RAYS = THREADS * LIGHT_GROUPS;
// What is left of the golden ratio after the 1: steps of it around a circle never line up.
static const float GOLDEN_STEP = 0.61803399;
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
    return celestialShare(ray.tint);
}

[shader("compute")]
[numthreads(GROUP_SIDE, GROUP_SIDE, 1)]
void main(uint2 thread : SV_GroupThreadID, uint index : SV_GroupIndex, uint2 group : SV_GroupID)
{
    Random random = Random(thread + 1, frame.frameIndex, RANDOM_STREAM + group.x);
    RayQuery<RAY_FLAG_NONE> query;

    EyeLight light = EyeLight();
    if (frame.has(Feature::DiffuseGi | Feature::SpecularReflections))
    {
        float3 direction = directionOf(index * LIGHT_GROUPS + group.x);
        float3 incoming = lightAlong(query, frame.eye, direction, frame.cameraSkyLight, random);
        light.add(direction, incoming, 4 * PI / RAYS);
    }
    if (group.x == 0)
    {
        if (frame.has(Feature::EmissiveLights))
            addLamp(query, random, light);
        light.sun.rgb = sunShare(query, (float2(thread) + 0.5) / GROUP_SIDE) / THREADS;
    }

    if (index >= PAIRS)
        found[index - PAIRS] = light;
    GroupMemoryBarrierWithGroupSync();
    if (index < PAIRS)
        found[index].add(light);
    GroupMemoryBarrierWithGroupSync();
    // Shared memory works even without subgroup arithmetic.
    for (uint stride = PAIRS / 2; stride > 0; stride /= 2)
    {
        if (index < stride)
            found[index].add(found[index + stride]);
        GroupMemoryBarrierWithGroupSync();
    }
    if (index == 0)
    {
        EyeLight sum = found[0];
        if (group.x == 0)
            sum.sun.rgb *= cloudShadow(frame.eye);
        eyeLight[group.x + 1] = sum;
    }
}
