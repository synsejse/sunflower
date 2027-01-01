// How plants bend aside for whoever walks through them, and straighten up again.
module bending;

// A straight part of the way that someone has gone in the last moment. Mirrored in Stretch.java, 48 bytes.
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

// How far from someone's side plants lean, in blocks. Stretch.REACH_BLOCKS follows from it.
static const float REACH = 0.6;
// Maximum lean in radians. Tall grass should brush against a passing mob and stay upright.
static const float MAX_LEAN = 0.55;
// Near the center of a step the plant sinks slightly instead of flipping from one side to the other.
static const float LIE_DOWN_DISTANCE = 0.4;
// Tall plants have two blocks.
static const float MAX_STEM = 2;

// All quads use the middle of the block so the leaves keep their width. Blend the pushes from nearby steps
// so a change of direction or a second mob can't flip the plant from one side to the other.
public float3 bendOffset(Stretch* stretches, uint count, float height, float2 middle)
{
    float strongest = 0;
    float weight = 0;
    float3 tilt = 0;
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
        if (push <= 0)
            continue;

        // A grazing step has little say in the direction of a plant already pressed down.
        float influence = push * push;
        float2 sideways = away / max(distance, LIE_DOWN_DISTANCE);
        tilt += influence * clamp(stem, 0, MAX_STEM) * float3(sideways.x, 1, sideways.y);
        weight += influence;
        strongest = max(strongest, push);
    }
    if (weight == 0)
        return 0;

    float lean = MAX_LEAN * strongest;
    float sideways = sin(lean);
    return tilt / weight * float3(sideways, cos(lean) - 1, sideways);
}
