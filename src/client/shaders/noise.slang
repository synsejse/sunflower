// Random numbers whose error is spread evenly over neighbouring pixels and frames, where a denoiser removes it best.
module noise;

static const uint TILE_SIZE = 64;
static const uint SEQUENCE_FRAMES = 64;
// How far apart in the sequence successive frames of a pixel are. It keeps a pixel's samples well spread over time too.
static const uint FRAME_STRIDE = 288;
// The R2 sequence's steps of 1/p and 1/p^2, p being the plastic number, as fractions of 2^32. Integers wrap around
// without the rounding errors that floats would have so far into the sequence.
static const uint2 R2_STEP = uint2(3242174889, 2447445414);
public static const float PI = 3.14159265;

// Position along a Hilbert curve through a tile, on which neighbours in the sequence are neighbours on screen.
uint hilbertIndex(uint2 position)
{
    uint index = 0;
    for (uint level = TILE_SIZE / 2; level > 0; level /= 2)
    {
        uint2 region = select((position & level) != 0, uint2(1), uint2(0));
        index += level * level * ((3 * region.x) ^ region.y);
        if (region.y != 0)
            continue;

        if (region.x != 0)
            position = TILE_SIZE - 1 - position;
        position = position.yx;
    }
    return index;
}

// Two numbers in 0..1 for a pixel of a frame: the R2 low-discrepancy sequence along the Hilbert curve.
public float2 spatiotemporalNoise(uint2 pixel, uint frameIndex)
{
    uint index = hilbertIndex(pixel % TILE_SIZE) + FRAME_STRIDE * (frameIndex % SEQUENCE_FRAMES);
    return float2(index * R2_STEP + 0x80000000u) * exp2(-32.0);
}

// Independent random numbers, for choices that have no place among neighbours to be spread over.
public struct Random
{
    uint state;

    // `stream` tells apart the passes that use it.
    public __init(uint2 pixel, uint frameIndex, uint stream)
    {
        state = hash(pixel.x + hash(pixel.y + hash(frameIndex * 4 + stream)));
    }

    [mutating]
    public float next()
    {
        state = state * 747796405u + 2891336453u;
        // The upper 24 bits, so that the result never rounds up to 1.
        return float(permute(state) >> 8) * exp2(-24.0);
    }

    [mutating]
    public float2 next2()
    {
        float x = next();
        return float2(x, next());
    }

    // PCG-RXS-M-XS
    static uint permute(uint value)
    {
        uint word = ((value >> ((value >> 28) + 4)) ^ value) * 277803737u;
        return (word >> 22) ^ word;
    }

    static uint hash(uint value)
    {
        return permute(value * 747796405u + 2891336453u);
    }
};

// Three numbers in 0..1 that always belong to this cell of a grid.
public float3 cellNoise(int3 cell)
{
    uint x = Random.hash(uint(cell.x) + Random.hash(uint(cell.y) + Random.hash(uint(cell.z))));
    uint y = Random.hash(x);
    return float3(uint3(x, y, Random.hash(y)) >> 8) * exp2(-24.0);
}

// Smooth noise in 0..1 whose features are about one unit apart.
public float valueNoise(float3 position)
{
    int3 cell = int3(floor(position));
    float3 weights = smoothstep(0, 1, position - cell);
    float4 near, far;
    for (int corner = 0; corner < 4; corner++)
    {
        int3 offset = int3(corner & 1, corner >> 1, 0);
        near[corner] = cellNoise(cell + offset).x;
        far[corner] = cellNoise(cell + offset + int3(0, 0, 1)).x;
    }
    float4 layers = lerp(near, far, weights.z);
    float2 rows = lerp(layers.xz, layers.yw, weights.x);
    return lerp(rows.x, rows.y, weights.y);
}

// Maps the unit square to the unit disc with little distortion, so that evenly spread noise stays evenly spread.
public float2 concentricDisc(float2 noise)
{
    float2 offset = noise * 2 - 1;
    if (all(offset == 0))
        return 0;

    bool wide = abs(offset.x) > abs(offset.y);
    float radius = wide ? offset.x : offset.y;
    float angle = wide ? PI / 4 * (offset.y / offset.x) : PI / 2 - PI / 4 * (offset.x / offset.y);
    return radius * float2(cos(angle), sin(angle));
}

// The columns are two tangents and the axis itself.
public float3x3 basisAround(float3 axis)
{
    float3 helper = abs(axis.z) < 0.9 ? float3(0, 0, 1) : float3(1, 0, 0);
    float3 tangent = normalize(cross(helper, axis));
    return transpose(float3x3(tangent, cross(axis, tangent), axis));
}

// A direction to a random point of a disc around `axis`, uniform over the disc that has this radius at distance 1.
public float3 sampleDisc(float3 axis, float tanHalfAngle, float2 noise)
{
    return normalize(mul(basisAround(axis), float3(concentricDisc(noise) * tanHalfAngle, 1)));
}

// A direction above a surface, more often the more its light counts there.
public float3 sampleCosine(float3 normal, float2 noise)
{
    float2 offset = concentricDisc(noise);
    return mul(basisAround(normal), float3(offset, sqrt(saturate(1 - dot(offset, offset)))));
}

public float3 sampleSphere(float2 noise)
{
    float z = noise.x * 2 - 1;
    float angle = noise.y * 2 * PI;
    return float3(sqrt(saturate(1 - z * z)) * float2(cos(angle), sin(angle)), z);
}
