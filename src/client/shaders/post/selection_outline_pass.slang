// Draws the outline of the targeted block over the finished frame, in the styles of Complementary Shaders that
// vanilla's lines can't show (see SelectionOutlinePass).

// SelectionOutlineStyle, whose other values never get here.
static const uint STYLE_RAINBOW = 2;
static const uint STYLE_VERSATILE = 4;

// Of vanilla's lines.
static const float LINE_ALPHA = 0.4;
// Draws the lines this much closer to the camera than the block's faces, as vanilla does.
static const float VIEW_SHRINK = 1 - 1.0 / 256;

// 96 bytes, written by SelectionOutlinePass.write.
struct Outline
{
    // For positions relative to the camera.
    float4x4 worldToClip;
    // For STYLE_RAINBOW and STYLE_VERSATILE, just the brightness in each channel.
    float3 color;
    uint style;
    float2 screenSize;
    float lineWidthPixels;
    // Where in the rainbow the camera's own position is, from 0 to 1.
    float rainbowPhase;
};

// 32 bytes, relative to the camera; w is unused.
struct Edge
{
    float4 start;
    float4 end;
};

[[vk::push_constant]] ConstantBuffer<Outline> outline;
[[vk::binding(0)]] StructuredBuffer<Edge> edges;
// What the main target already shows.
[[vk::binding(1)]] Texture2D<float4> sceneColor;

struct LineVertex
{
    float4 clip : SV_Position;
    // Relative to the camera.
    float3 position;
};

// Two triangles for each edge, one instance.
[shader("vertex")]
LineVertex vertexMain(uint vertex : SV_VulkanVertexID, uint instance : SV_VulkanInstanceID)
{
    static const float2 CORNERS[6] = { { 0, -1 }, { 0, 1 }, { 1, 1 }, { 0, -1 }, { 1, 1 }, { 1, -1 } };

    Edge edge = edges[instance];
    float2 corner = CORNERS[vertex];
    float3 position = corner.x == 0 ? edge.start.xyz : edge.end.xyz;
    float4 clip = mul(outline.worldToClip, float4(position * VIEW_SHRINK, 1));

    // How the line runs on the screen. Going by its derivative instead of by a second point stays right when a part of
    // the line is behind the camera.
    float4 clipStep = mul(outline.worldToClip, float4(edge.end.xyz - edge.start.xyz, 0));
    float2 screenStep = (clipStep.xy * clip.w - clip.xy * clipStep.w) * outline.screenSize;
    float2 screenNormal = float2(-screenStep.y, screenStep.x) / max(length(screenStep), 1e-12);
    clip.xy += screenNormal * corner.y * outline.lineWidthPixels / outline.screenSize * clip.w;
    return { clip, position };
}

float3 rainbow(float3 position)
{
    float phase = frac(outline.rainbowPhase + (position.x + position.y + position.z) * 0.2);
    float3 hue = saturate(abs((phase * 6 + float3(0, 4, 2)) % 6 - 3) - 1);
    return hue * float3(3, 2, 3);
}

// Bright on what is dark and dark on what is bright.
float3 versatile(float3 scene)
{
    // The thin black line below.
    scene *= 0.9;
    float contrast = 1 - dot(scene, float3(0.25, 0.45, 0.1));
    for (uint i = 0; i < 5; i++)
        contrast = smoothstep(0, 1, contrast);
    return lerp(scene, 3 * (scene + 0.2) * contrast * outline.color, 0.3);
}

// Blends on its own, so that the lines don't add up where they meet.
[shader("fragment")]
float4 fragmentMain(LineVertex input) : SV_Target
{
    uint2 size;
    sceneColor.GetDimensions(size.x, size.y);
    uint2 margin = (size - uint2(outline.screenSize)) / 2;
    float3 scene = sceneColor.Load(int3(uint2(input.clip.xy) + margin, 0)).rgb;
    if (outline.style == STYLE_VERSATILE)
        return float4(versatile(scene), 1);

    float3 color = outline.style == STYLE_RAINBOW ? rainbow(input.position) * outline.color : outline.color;
    return float4(lerp(scene, color, LINE_ALPHA), 1);
}
