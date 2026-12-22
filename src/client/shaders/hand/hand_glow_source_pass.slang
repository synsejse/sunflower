// Halves the light of the player's hands from hand_pass.slang into the largest level of their bloom. The picture's own
// starts the same way, see bloom_extract_pass.slang.
import hand.hand_settings;

[[vk::binding(1, 1)]] Texture2D<float4> handLight;
[[vk::binding(2, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> levelOutput;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    uint2 size;
    levelOutput.GetDimensions(size.x, size.y);
    if (any(pixel >= size))
        return;

    uint2 first = pixel * 2;
    if (any(first + 1 < hand.areaCorner) || any(first >= hand.areaCorner + hand.areaSize))
    {
        levelOutput[pixel] = 0;
        return;
    }

    float3 sum = 0;
    for (uint i = 0; i < 4; i++)
    {
        uint2 source = pixel * 2 + uint2(i & 1, i >> 1);
        // Outside of the area is what earlier frames have left.
        if (all(source >= hand.areaCorner) && all(source < hand.areaCorner + hand.areaSize))
            sum += handLight[source].rgb;
    }
    levelOutput[pixel] = sum / 4;
}
