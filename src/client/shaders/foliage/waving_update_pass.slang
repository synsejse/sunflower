// Copies the vertices of a section's foliage out of vanilla's buffer, moved to where wind and whoever walks through it
// have them this frame.
import foliage.bending;
import foliage.waving;
import geometry.vertex_light_word;

// Mirrored in WavingFoliage.displace, 88 bytes.
struct WavingUpdate
{
    FoliageWind wind;
    // The section's corner, relative to the camera.
    float3 origin;
    uint vertexCount;
    uint2 source;
    uint2 target;
    // float3 per vertex.
    uint2 lastPositions;
    // Of those who walk through the section, Stretch.
    uint2 stretches;
    uint stretchCount;
    uint initialize;
};

[[vk::push_constant]] ConstantBuffer<WavingUpdate> push;

// DefaultVertexFormat.BLOCK, see terrain.slang.
static const uint VERTEX_WORDS = 7;
static const uint LIGHT_WORD = 6;

[shader("compute")]
[numthreads(64, 1, 1)]
void main(uint vertex : SV_DispatchThreadID)
{
    if (vertex >= push.vertexCount)
        return;

    uint* source = bit_cast<uint*>(push.source) + vertex * VERTEX_WORDS;
    uint* target = bit_cast<uint*>(push.target) + vertex * VERTEX_WORDS;
    float3 position = asfloat(uint3(source[0], source[1], source[2]));
    LightWord word = LightWord(source[LIGHT_WORD]);
    float3 offset = windOffset(push.wind, push.origin + position, word);
    if (word.bends)
        offset += bendOffset(bit_cast<Stretch*>(push.stretches), push.stretchCount, position);
    position += offset;

    float3 last = push.initialize != 0 ? position : asfloat(uint3(target[0], target[1], target[2]));
    float* lastPositions = bit_cast<float*>(push.lastPositions) + vertex * 3;
    lastPositions[0] = last.x;
    lastPositions[1] = last.y;
    lastPositions[2] = last.z;

    target[0] = asuint(position.x);
    target[1] = asuint(position.y);
    target[2] = asuint(position.z);
    // The moving buffer lives as long as this source mesh. Only positions change on refits.
    if (push.initialize == 0)
        return;

    for (uint word = 3; word < VERTEX_WORDS; word++)
        target[word] = source[word];
}
