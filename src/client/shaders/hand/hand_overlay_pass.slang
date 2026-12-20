// Lays the picture of the player's hands from hand_pass.slang over vanilla's main target (see HandLayerPass), and the
// glow of a light in them from hand_glow_pass.slang over both. Only glow needs to read the world in linear light.
import common.color;

// 32 bytes, written by HandLayerPass.draw.
struct Layer
{
    // The corner of the part of the display that the hands are in, in pixels, and its size.
    uint2 corner;
    uint2 size;
    float2 displaySize;
    // Whether they glow, which reaches all of the display.
    uint glows;
    // Counts the frames, for noise that differs between them.
    uint frameIndex;
};

[[vk::push_constant]] ConstantBuffer<Layer> layer;
[[vk::binding(0)]] Texture2D<float4> handPicture;
// What the target showed before this, where this draws.
[[vk::binding(1)]] Texture2D<float4> behindHands;
// Not valid unless they glow.
[[vk::binding(2)]] Sampler2D<float4> handGlow;

// Less light than this changes nothing that 8 bits can show.
static const float MIN_GLOW = 1e-4;

// Interleaved gradient noise (Jimenez 2014), moved from frame to frame. From 0 to 1.
float noiseAt(float2 position)
{
    position += 5.588238 * (layer.frameIndex % 64);
    return frac(52.9829189 * frac(dot(position, float2(0.06711056, 0.00583715))));
}

// Two triangles that cover what is drawn.
[shader("vertex")]
float4 vertexMain(uint vertex : SV_VulkanVertexID) : SV_Position
{
    static const float2 CORNERS[6] = { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 0, 0 }, { 1, 1 }, { 1, 0 } };

    if (layer.glows != 0)
        return float4(CORNERS[vertex] * 2 - 1, 0, 1);

    float2 pixel = layer.corner + CORNERS[vertex] * layer.size;
    return float4(pixel / layer.displaySize * 2 - 1, 0, 1);
}

[shader("fragment")]
float4 fragmentMain(float4 position : SV_Position) : SV_Target
{
    uint2 pixel = uint2(position.xy);
    // With no glow the triangles cover exactly the hand rectangle. The attachment blends premultiplied RGB.
    if (layer.glows == 0)
        return handPicture.Load(int3(pixel, 0));

    float4 behind = behindHands.Load(int3(pixel, 0));
    float3 shown = behind.rgb;
    // Outside of the area is what earlier frames have left.
    if (all(pixel >= layer.corner) && all(pixel < layer.corner + layer.size))
    {
        // Its colors are multiplied by their alpha, which is how much of the world a pixel hides.
        float4 hands = handPicture.Load(int3(pixel, 0));
        shown = hands.rgb + shown * (1 - hands.a);
    }

    float3 glow = handGlow.SampleLevel(position.xy / layer.displaySize, 0).rgb;
    // A glow fades more finely than 8 bits can show, and the picture's own noise doesn't hide its steps.
    if (luminance(glow) > MIN_GLOW)
        shown = linearToSrgb(srgbToLinear(shown) + glow) + (noiseAt(position.xy) - 0.5) / 255;

    // This includes the world already. The attachment keeps its original alpha.
    return float4(shown, 1);
}
