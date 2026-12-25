// Light-emitting blocks, and the one in the player's hand. LightGridBuilder lays the buffer out: a grid of cells around
// the camera, each with an alias table of the clusters of emitters that reach it, and a hash table to find the emitter
// in a block.
module light_grid;
import common.color;
import common.frame;
import common.math;
import common.noise;
import common.scene_effects;
import geometry.ray_traversal;
import geometry.terrain;
import translucency.translucent_rays;

// Immutable per grid revision. Five header words give four offsets and the hash table size in bits.
// Each cell holds its first entry and entry count. A cell that only one cluster reaches holds that cluster's word in
// place of its first entry and has no alias table.
[[vk::binding(4, 0)]] ByteAddressBuffer lightGrid;

// All mirrored in LightGridBuilder.
public static const float CELL_BLOCKS = 8;
static const int3 CELL_COUNT = int3(32, 16, 32);
static const uint CELLS = 8;
static const uint CELL_WORDS = 2;
static const uint ENTRY_WORDS = 3;
static const uint EMITTER_WORDS = 12;
static const uint EMITTER_HAZE_WORD = 8;
static const uint EMITTER_NEW_WORD = 11;
static const uint TABLE_WORDS = 2;
static const uint CLUSTER_COUNT_BITS = 8;
static const uint ENTRY_CLUSTER_BITS = 20;
static const uint HASH_MULTIPLIER = 0x9E3779B1;

static const uint NO_EMITTER = 0xFFFFFFFF;
// Keys have 31 bits, as in RTXDI's reservoirs. Held and entity lights have the highest set, which
// LightGridBuilder.blockKey leaves clear.
public static const uint HELD_KEY = 0x7FFFFFFF;
static const float HELD_RADIUS = 0.1;
// So that a torch doesn't outshine its flame on its own handle.
static const float HAND_LIGHT_SHARE = 0.4;
// The keys right before the held light's stand for the slots of sceneEffects.entityLights.
static const uint FIRST_ENTITY_KEY = HELD_KEY - ENTITY_LIGHT_SLOTS;
// Lights are sampled on a sphere within the cube that shadow rays stop at.
static const float SAMPLED_RADIUS = 0.85;
// Keeps rays from ending on the surface of the emitter's block.
static const float EMITTER_BIAS = 5e-3;
// Nearer than this, lamps would outshine everything on their own frames and posts.
static const float FULL_LIGHT_DISTANCE = 0.5;
// The same for the walls of a tunnel and the block that someone mines, which the light in a hand is right next to.
static const float HELD_FULL_LIGHT_DISTANCE = 1;
// Blocks over which the grid gives way to vanilla's block light at its edge.
static const float EDGE_FADE_BLOCKS = 16;

// How bright the brightest texels of a block at light level 15 are.
static const float GLOW_RADIANCE = 4;
// The range of light level 15, LightGridBuilder.RANGE_PER_LEVEL.
static const float EMITTER_MAX_RANGE = 18.75;

public struct Emitter
{
    public float3 position;
    // Half the side of the cube that holds everything that glows.
    public float radius;
    public float3 radiance;
    public float range;
    // From here on inwards its light gets no brighter.
    public float fullLightDistance;
    // Where its other words are, only for those in the grid.
    public uint address;

    // Light in the air right at the emitter, before it fades with the distance.
    public float3 haze()
    {
        return asfloat(lightGrid.Load3(address + EMITTER_HAZE_WORD * 4));
    }

    public float3 samplePoint(float2 noise)
    {
        return position + sampleSphere(noise) * radius * SAMPLED_RADIUS;
    }

    // Light over pi on a surface that faces `point` of this emitter, unless something is in between.
    public float3 radianceAt(float3 surfacePosition, float3 point)
    {
        float3 toCenter = position - surfacePosition;
        float relative = dot(toCenter, toCenter) / (range * range);
        float window = saturate(1 - relative * relative);
        float3 toPoint = point - surfacePosition;
        float falloff = max(dot(toPoint, toPoint) + radius * radius, fullLightDistance * fullLightDistance);
        return radiance * frame.blockLightIntensity * window * window / falloff;
    }

    // How far a ray to this emitter goes until it reaches the cube, 0 or less from within.
    public float distanceToCube(float3 origin, float3 direction)
    {
        float3 inverse = 1 / select(abs(direction) < 1e-6, 1e-6, direction);
        float3 entries = (position - origin) * inverse - radius * abs(inverse);
        return max(entries.x, max(entries.y, entries.z)) - EMITTER_BIAS;
    }
};

uint word(uint index)
{
    return lightGrid.Load(index * 4);
}

// LightGridBuilder.blockKey for a block counted from the grid's corner.
uint blockKey(int3 block)
{
    uint x = ((frame.lightGridKey & 0x7FF) + block.x) & 0x7FF;
    uint z = ((frame.lightGridKey >> 11 & 0x7FF) + block.z) & 0x7FF;
    uint y = ((frame.lightGridKey >> 22) + block.y) & 0xFF;
    return x | z << 11 | y << 22;
}

uint findEmitter(uint key)
{
    uint bits = word(4);
    uint slot = key * HASH_MULTIPLIER >> (32 - bits);
    while (true)
    {
        uint2 entry = lightGrid.Load2((word(3) + slot * TABLE_WORDS) * 4);
        if (entry.y == 0)
            return NO_EMITTER;
        if (entry.x == key)
            return entry.y - 1;
        slot = (slot + 1) & ((1u << bits) - 1);
    }
}

Emitter loadEmitter(uint index)
{
    uint address = (word(2) + index * EMITTER_WORDS) * 4;
    float4 shape = asfloat(lightGrid.Load4(address));
    float4 light = asfloat(lightGrid.Load4(address + 16));
    return { frame.lightGridOrigin + shape.xyz, shape.w, light.xyz, light.w, FULL_LIGHT_DISTANCE, address };
}

public bool hasHeldLight()
{
    return frame.heldLightRange > 0;
}

public Emitter heldEmitter()
{
    return { frame.heldLightPosition, HELD_RADIUS, frame.heldLightRadiance, frame.heldLightRange,
        HELD_FULL_LIGHT_DISTANCE, 0 };
}

// The same light on the hands themselves, over pi. They aren't where they seem to be, and neither is it, so this takes
// them for an arm's length apart, with the light on the side that the player sees.
public float3 heldLightOnHand(float3 normal)
{
    if (!hasHeldLight())
        return 0;

    float facing = 0.5 - 0.5 * dot(normal, frame.cameraForward);
    return frame.heldLightRadiance * frame.blockLightIntensity * facing * HAND_LIGHT_SHARE;
}

// One of several draws from the lights of entities, each from its own share of them. They are too few and move too much
// for the grid. `probability` is that of exactly this light.
public Emitter drawEntityLight(uint draw, uint drawCount, inout Random random, out uint key, out float probability)
{
    uint count = sceneEffects.entityLightCount;
    uint slot = min(uint((draw + random.next()) * count / drawCount), count - 1);
    key = FIRST_ENTITY_KEY + slot;
    probability = 1.0 / count;
    EntityLight light = sceneEffects.entityLights[slot];
    return { light.position, light.radius, light.radiance, light.range, FULL_LIGHT_DISTANCE, 0 };
}

// Finds what a key of this or an earlier frame stands for. False if it is gone.
public bool emitterOf(uint key, out Emitter emitter)
{
    emitter = {};
    if (key == HELD_KEY)
    {
        emitter = heldEmitter();
        return hasHeldLight();
    }

    if (key >= FIRST_ENTITY_KEY)
    {
        EntityLight light = sceneEffects.entityLights[key - FIRST_ENTITY_KEY];
        emitter = { light.position, light.radius, light.radiance, light.range, FULL_LIGHT_DISTANCE, 0 };
        return light.range > 0;
    }

    uint index = findEmitter(key);
    if (index == NO_EMITTER)
        return false;

    emitter = loadEmitter(index);
    return true;
}

// Whether a key stands for a light that is there in this frame for the first time, as far as the grid can tell. It
// can't for those of entities.
public bool isNewEmitter(uint key)
{
    if (key == HELD_KEY)
        return !frame.has(Kept::HeldLight);
    if (frame.has(Kept::LightGrid) || key >= FIRST_ENTITY_KEY)
        return false;

    uint index = findEmitter(key);
    return index != NO_EMITTER && word(word(2) + index * EMITTER_WORDS + EMITTER_NEW_WORD) != 0;
}

// A cluster's word, from LightGridBuilder.build: its first emitter above CLUSTER_COUNT_BITS, how many it has below.
uint clusterFirstEmitter(uint cluster)
{
    return cluster >> CLUSTER_COUNT_BITS;
}

uint clusterEmitterCount(uint cluster)
{
    return cluster & ((1u << CLUSTER_COUNT_BITS) - 1);
}

// All emitters that reach the cell a position lies in.
public struct LightCell
{
    // With only one entry LightGridBuilder puts the packed cluster itself here.
    uint firstEntry;
    uint entryCount;

    public __init(float3 position)
    {
        int3 cell = int3(floor((position - frame.lightGridOrigin) / CELL_BLOCKS));
        if (any(cell < 0) || any(cell >= CELL_COUNT))
        {
            firstEntry = 0;
            entryCount = 0;
            return;
        }

        uint index = cell.x + CELL_COUNT.x * (cell.y + CELL_COUNT.y * cell.z);
        uint2 entries = lightGrid.Load2((CELLS + index * CELL_WORDS) * 4);
        firstEntry = entries.x;
        entryCount = entries.y;
    }

    public bool isEmpty()
    {
        return entryCount == 0;
    }

    // Draws one of them at random, rather a near or bright one. `probability` is that of exactly this emitter.
    public Emitter draw(inout Random random, out uint key, out float probability)
    {
        float entryNoise = random.next();
        return draw(entryNoise, random, key, probability);
    }

    // The same with a number from 0 to 1 that mostly decides which one it is, for noise that is spread evenly.
    public Emitter draw(float entryNoise, inout Random random, out uint key, out float probability)
    {
        // Keep the noise for the point on the emitter the same even when there is no alias to choose.
        float aliasNoise = random.next();
        uint cluster = firstEntry;
        if (entryCount == 1)
        {
            probability = 1.0 / clusterEmitterCount(cluster);
        }
        else
        {
            uint entries = word(0) + firstEntry * ENTRY_WORDS;
            uint index = min(uint(entryNoise * entryCount), entryCount - 1);
            uint3 entry = lightGrid.Load3((entries + index * ENTRY_WORDS) * 4);
            if (aliasNoise >= asfloat(entry.y))
                entry = lightGrid.Load3((entries + (entry.x >> ENTRY_CLUSTER_BITS) * ENTRY_WORDS) * 4);
            probability = asfloat(entry.z);
            cluster = word(word(1) + (entry.x & ((1u << ENTRY_CLUSTER_BITS) - 1)));
        }
        uint count = clusterEmitterCount(cluster);
        uint emitterIndex = clusterFirstEmitter(cluster) + min(uint(random.next() * count), count - 1);

        Emitter emitter = loadEmitter(emitterIndex);
        // Its center always lies within its block.
        key = blockKey(int3(floor(emitter.position - frame.lightGridOrigin)));
        return emitter;
    }
};

// 1 where the grid has all lights, falling to 0 towards its edge.
public float lightGridCoverage(float3 position)
{
    if (!frame.has(Feature::EmissiveLights))
        return 0;

    float3 size = CELL_COUNT * CELL_BLOCKS;
    float3 fromCorner = position - frame.lightGridOrigin;
    float3 fromEdge = min(fromCorner, size - fromCorner);
    return saturate(min(fromEdge.x, min(fromEdge.y, fromEdge.z)) / EDGE_FADE_BLOCKS);
}

// Finds the emitter that a terrain surface belongs to. False if there is none.
public bool emitterBehind(float3 position, float3 geometricNormal, out Emitter emitter)
{
    emitter = {};
    if (!frame.has(Feature::EmissiveLights))
        return false;

    int3 block = int3(floor(position - geometricNormal * 0.01 - frame.lightGridOrigin));
    if (any(block < 0) || any(block >= CELL_COUNT * CELL_BLOCKS))
        return false;

    uint index = findEmitter(blockKey(block));
    if (index == NO_EMITTER)
        return false;

    emitter = loadEmitter(index);
    return true;
}

// How much the block that a terrain surface belongs to glows, from 0 to 1.
public float blockGlow(float3 position, float3 geometricNormal, float blockLight)
{
    // Next to an emitter there always is block light, which settles it for nearly all surfaces.
    Emitter emitter;
    if (blockLight <= 0 || !emitterBehind(position, geometricNormal, emitter))
        return 0;

    return saturate(emitter.range / EMITTER_MAX_RANGE);
}

// What a surface with this texture color gives off if all of it glows.
public float3 fullGlow(float3 srgbAlbedo, float glow)
{
    return srgbToLinear(srgbAlbedo) * glow * glow * GLOW_RADIANCE * frame.blockLightIntensity;
}

// The same where only bright texels do: those of the flame, not of the torch.
public float3 emittedLight(float3 srgbAlbedo, float glow)
{
    float brightness = max3(srgbAlbedo.r, srgbAlbedo.g, srgbAlbedo.b);
    return fullGlow(srgbAlbedo, glow) * smoothstep(0.45, 0.85, brightness);
}

// The player's own body would hide what its hand holds, and the light of everything else from the camera inside of it.
public uint shadowCasters(uint key, bool fromCamera)
{
    return key == HELD_KEY || fromCamera ? MASK_OPAQUE : MASK_SOLID;
}

// Whether something stands between a surface and this point of an emitter. `origin` is the ray's, off the surface.
public bool isShaded(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, uint key, Emitter emitter, float3 point)
{
    float3 direction = directionOrZero(point - origin);
    uint mask = shadowCasters(key, false);
    return isOccluded(query, origin, direction, emitter.distanceToCube(origin, direction), mask);
}

// The share of the emitter's light that arrives, linear: 0 where something opaque shades it, and colored behind stained
// glass. `fromCamera` is for an `origin` at the camera.
public float3 emitterTint(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, uint key, Emitter emitter, float3 point,
                          bool fromCamera = false)
{
    float3 direction = directionOrZero(point - origin);
    uint mask = shadowCasters(key, fromCamera) | MASK_TRANSLUCENT;
    return lightShare(query, origin, direction, emitter.distanceToCube(origin, direction), mask);
}
