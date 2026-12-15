// Lights the G-buffer, blends the translucent layer over it and maps the result to the display. Traces nothing.
import color;
import frame;
import lighting;
import sky;

// The order of CompositePass.INPUTS.
[[vk::binding(1)]] Texture2D<float4> albedoImage;
[[vk::binding(2)]] Texture2D<float4> normalRoughnessImage;
[[vk::binding(3)]] Texture2D<float> viewZImage;
[[vk::binding(4)]] Texture2D<float4> motionVectorImage;
[[vk::binding(5)]] Texture2D<float4> surfaceMetaImage;
[[vk::binding(6)]] Texture2D<float4> translucentAddImage;
[[vk::binding(7)]] Texture2D<float4> translucentMulImage;
[[vk::binding(8)]] Texture2D<float> sunShadowImage;
// Last frame's colorOutput, bilinear.
[[vk::binding(9)]] Sampler2D<float4> prevColor;
[[vk::binding(10)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> colorOutput;
// Kept apart from colorOutput, which next frame compares itself to.
[[vk::binding(11)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;

static const float3 DEBUG_SKY = 0.05;
static const float3 DEBUG_OUT_OF_BOUNDS = float3(1, 0, 1);

float3 opaqueColor(uint2 pixel)
{
    float4 albedo = albedoImage[pixel];
    if (isSky(albedo.a))
    {
        if (frame.hasSky == 0)
            return srgbToLinear(frame.fogColor);

        float3 direction = cameraRay(pixel);
        return skyColor(direction, frame.sunDirection) + sunDisc(direction, frame.sunDirection) * frame.sunStrength;
    }

    float3 color = srgbToLinear(albedo.rgb);
    if (!isLit(albedo.a))
        return color;

    float4 meta = surfaceMetaImage[pixel];
    return color * illumination(normalRoughnessImage[pixel].xyz, meta.b, meta.a, sunShadowImage[pixel]);
}

// Black where last frame's image, moved along the motion vectors, matches this one.
float3 reprojectionError(uint2 pixel, float3 finalColor)
{
    if (frame.hasHistory == 0)
        return 0;

    float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
    if (any(prevUv < 0) || any(prevUv > 1))
        return DEBUG_OUT_OF_BOUNDS;

    return abs(prevColor.SampleLevel(prevUv, 0).rgb - finalColor) * 4;
}

float3 debugColor(uint2 pixel, float3 finalColor)
{
    bool sky = isSky(albedoImage[pixel].a);
    switch (frame.debugView)
    {
    case DEBUG_ALBEDO:
        return sky ? DEBUG_SKY : albedoImage[pixel].rgb;
    case DEBUG_NORMALS:
        return sky ? DEBUG_SKY : normalRoughnessImage[pixel].xyz * 0.5 + 0.5;
    case DEBUG_VIEW_Z:
        return sky ? 0 : 1 / (1 + abs(viewZImage[pixel]) * 0.04);
    case DEBUG_MOTION_VECTORS:
    {
        float4 motion = motionVectorImage[pixel];
        return float3(abs(motion.xy) * 40, motion.w > 0.5 ? 0.35 : 0);
    }
    case DEBUG_MOTION_REPROJECTION:
        return reprojectionError(pixel, finalColor);
    case DEBUG_SUN_SHADOW:
        return sky ? 0.2 : sunShadowImage[pixel];
    default:
        return finalColor;
    }
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float3 color = opaqueColor(pixel) * translucentMulImage[pixel].rgb + translucentAddImage[pixel].rgb;
    float3 finalColor = linearToSrgb(filmic(color * frame.exposure));
    colorOutput[pixel] = float4(finalColor, 1);

    if (frame.debugView != DEBUG_NONE)
        debugOutput[pixel] = float4(debugColor(pixel, finalColor), 1);
}
