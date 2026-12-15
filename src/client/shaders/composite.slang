// Lights the G-buffer, blends the translucent layer over it and maps the result to the display. Traces nothing.
import brdf;
import color;
import frame;
import lighting;
import lights;
import sky;
import surface;

// The order of CompositePass.INPUTS.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(6, 1)]] Texture2D<float4> translucentMulImage;
[[vk::binding(7, 1)]] Texture2D<float> sunShadowImage;
[[vk::binding(8, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(9, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(10, 1)]] Texture2D<float4> specularImage;
// Last frame's colorOutput, bilinear.
[[vk::binding(11, 1)]] Sampler2D<float4> prevColor;
[[vk::binding(12, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> colorOutput;
// Kept apart from colorOutput, which next frame compares itself to.
[[vk::binding(13, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;

// The sun's reflection on a smooth surface would be brighter than the sun as the sky shows it.
static const float MAX_SUN_HIGHLIGHT = 12;
static const float SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ = 0.004;
static const float3 DEBUG_SKY = 0.05;
static const float3 DEBUG_OUT_OF_BOUNDS = float3(1, 0, 1);

float3 toDisplay(float3 color)
{
    return linearToSrgb(filmic(color * frame.exposure));
}

// `albedo` as in the image.
float3 litColor(uint2 pixel, float4 albedo)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float3 sun = sunRadiance() * sunShadowImage[pixel];
    bool hasHighlights = (frame.specularReflections | frame.emissiveLights) != 0;

    float3 diffuse = sun * max(dot(surface.normal, frame.sunDirection), 0) + MIN_LIGHT
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (frame.diffuseGi == 0)
        diffuse += ambientIllumination(surface.normal, surface.skyLight);
    if ((frame.diffuseGi | frame.emissiveLights) != 0)
        diffuse += diffuseImage[pixel].rgb;

    float reflectance = 0;
    float3 specular = 0;
    if (hasHighlights)
    {
        reflectance = specularReflectance(saturate(dot(surface.normal, surface.view)), surface.roughness);
        specular = specularImage[pixel].rgb * reflectance;
    }
    if (frame.specularReflections != 0)
    {
        // As wide as the sun's disc at least.
        float roughness = sqrt(surface.roughness * surface.roughness + SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ);
        specular += sun * min(specularResponse(surface.normal, surface.view, frame.sunDirection, roughness),
            MAX_SUN_HIGHLIGHT);
    }

    return srgbToLinear(albedo.rgb) * diffuse * (1 - reflectance) + specular
        + emittedLight(albedo.rgb, glowOf(albedo.a));
}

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

    return isLit(albedo.a) ? litColor(pixel, albedo) : srgbToLinear(albedo.rgb);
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
    case DEBUG_RESTIR_DI:
        return frame.emissiveLights != 0 ? toDisplay(emissiveDiffuseImage[pixel].rgb) : 0;
    case DEBUG_DIFFUSE_GI:
        return (frame.diffuseGi | frame.emissiveLights) != 0 ? toDisplay(diffuseImage[pixel].rgb) : 0;
    case DEBUG_SPECULAR_GI:
        return (frame.specularReflections | frame.emissiveLights) != 0
            ? toDisplay(specularImage[pixel].rgb)
            : 0;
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
    float3 finalColor = toDisplay(color);
    colorOutput[pixel] = float4(finalColor, 1);

    if (frame.debugView != DEBUG_NONE)
        debugOutput[pixel] = float4(debugColor(pixel, finalColor), 1);
}
