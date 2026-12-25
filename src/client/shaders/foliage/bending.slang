// How plants bend aside for whoever walks through them, and straighten up again.
module bending;

// A straight part of the way that someone has gone in the last moment. Mirrored in Footprints.Stretch, 48 bytes.
public struct Stretch
{
    // Between the feet, relative to the section's corner.
    float3 from;
    // 0 where someone is now, 1 where plants have straightened up again.
    float fromAge;
    float3 to;
    float toAge;
    // Of whoever went there.
    float radius;
    float height;
    float2 padding;
};

// How far from someone's side plants lean, in blocks. Footprints.Stretch.REACH_BLOCKS follows from it.
static const float REACH = 0.6;
// Right beside someone, in radians.
static const float MAX_LEAN = 1.1;
// Someone's middle passes over a plant without tossing it from one side to the other: closer than this, it lies down.
static const float LIE_DOWN_DISTANCE = 0.25;
// Tall plants have two blocks.
static const float MAX_STEM = 2;

// How far a vertex above the roots of a plant moves, for the way that pushes it the most. `middle` is that of its block
// in x and z: if all of the plant goes the same way, leaves keep their width and stay together.
public float3 bendOffset(Stretch* stretches, uint count, float height, float2 middle)
{
    float strongest = 0;
    float3 offset = 0;
    for (uint i = 0; i < count; i++)
    {
        Stretch stretch = stretches[i];
        float2 way = stretch.to.xz - stretch.from.xz;
        float squaredLength = dot(way, way);
        float share = squaredLength > 1e-6 ? saturate(dot(middle - stretch.from.xz, way) / squaredLength) : 1;
        float3 feet = lerp(stretch.from, stretch.to, share);
        float2 away = middle - feet.xz;
        float distance = length(away);
        float stem = height - feet.y;

        float push = 1 - smoothstep(0, REACH, distance - stretch.radius);
        push *= 1 - smoothstep(0, 1, lerp(stretch.fromAge, stretch.toAge, share));
        // Neither for whoever jumps over it nor for whoever is below the ground.
        push *= smoothstep(-0.25, 0.25, stem) * (1 - smoothstep(0, 1, stem - stretch.height));
        if (push <= strongest)
            continue;

        strongest = push;
        float lean = MAX_LEAN * push;
        stem = clamp(stem, 0, MAX_STEM);
        float2 sideways = away / max(distance, LIE_DOWN_DISTANCE) * sin(lean);
        offset = stem * float3(sideways.x, cos(lean) - 1, sideways.y);
    }
    return offset;
}
