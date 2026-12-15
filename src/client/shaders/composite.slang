// Lights the G-buffer, blends fog, the translucent layer and the volumetrics over it and maps the result to the display.
// Traces nothing.
import brdf;
import color;
import fog;
import frame;
import lighting;
import lights;
import noise;
import sky;
import surface;

// The order of CompositePass.INPUTS.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(6, 1)]] Texture2D<float4> translucentMulImage;
[[vk::binding(7, 1)]] Texture2D<float> sunShadowImage;
[[vk::binding(8, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(9, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(10, 1)]] Texture2D<float4> specularImage;
// At half resolution, see volumetric.slang. Only valid with one of its settings on.
[[vk::binding(11, 1)]] Texture2D<float4> volumetricsImage;
// Last frame's colorOutput, bilinear.
[[vk::binding(12, 1)]] Sampler2D<float4> prevColor;
[[vk::binding(13, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> colorOutput;
// Kept apart from colorOutput, which next frame compares itself to.
[[vk::binding(14, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;

// The sun's reflection on a smooth surface would be brighter than the sun as the sky shows it.
static const float MAX_SUN_HIGHLIGHT = 12;
static const float SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ = 0.004;
// How much two depths may differ, relative to the nearer one, to count as the same surface.
static const float DEPTH_TOLERANCE = 0.06;
// In texels of the volumetrics.
static const int UPSAMPLE_RADIUS = 3;
// Beyond this, most of what volumetrics show is in front of everything.
static const float VOLUMETRIC_RANGE = 192;
static const float3 DEBUG_SKY = 0.05;
static const float3 DEBUG_OUT_OF_BOUNDS = float3(1, 0, 1);

float3 toDisplay(float3 color)
{
    return linearToSrgb(filmic(color * frame.exposure));
}

// The gradients of sky and fog are finer than 8 bits can show. Noise of up to one step either way hides the edges between
// steps.
float dither(uint2 pixel)
{
    float2 noise = spatiotemporalNoise(pixel, frame.frameIndex);
    return (noise.x + noise.y - 1) / 255;
}

// `albedo` as in the image.
float3 litColor(uint2 pixel, float4 albedo)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float3 sun = directRadiance() * sunShadowImage[pixel];
    bool hasHighlights = (frame.specularReflections | frame.emissiveLights) != 0;

    float3 diffuse = sun * max(dot(surface.normal, frame.lightDirection), 0) + MIN_LIGHT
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
        // The End's light has no disc that reflection rays could show.
        float share = frame.dimension == DIM_OVERWORLD ? 1 - mirrorShare(surface.roughness) : 1;
        // As wide as the sun's disc at least.
        float roughness = sqrt(surface.roughness * surface.roughness + SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ);
        specular += sun * share
            * min(specularResponse(surface.normal, surface.view, frame.lightDirection, roughness), MAX_SUN_HIGHLIGHT);
    }

    return srgbToLinear(albedo.rgb) * diffuse * (1 - reflectance) + specular
        + emittedLight(albedo.rgb, glowOf(albedo.a));
}

float3 opaqueColor(uint2 pixel)
{
    float4 albedo = albedoImage[pixel];
    if (isSky(albedo.a))
        return skyWithDisc(cameraRay(pixel));

    return isLit(albedo.a) ? litColor(pixel, albedo) : srgbToLinear(albedo.rgb);
}

// The volumetrics at a pixel, from the texels around it. Only those at about the same depth count, so that they end
// where a surface does. The four nearest ones would do, but each is the result of random samples.
float4 upsampledVolumetrics(uint2 pixel)
{
    if ((frame.volumetricLight | frame.coloredLightFog) == 0)
        return float4(0, 0, 0, 1);

    float viewZ = viewZImage[pixel];
    int2 size = int2((frame.size + VOLUMETRIC_DIVISOR - 1) / VOLUMETRIC_DIVISOR);
    int2 corner = int2(pixel / VOLUMETRIC_DIVISOR) - (UPSAMPLE_RADIUS - 1);
    float4 sum = 0;
    float weightSum = 0;
    float4 nearest = 0;
    float nearestDifference = 1e30;
    for (int y = 0; y < 2 * UPSAMPLE_RADIUS; y++)
    {
        for (int x = 0; x < 2 * UPSAMPLE_RADIUS; x++)
        {
            int2 texel = clamp(corner + int2(x, y), 0, size - 1);
            int2 source = texel * int(VOLUMETRIC_DIVISOR);
            float4 value = volumetricsImage[texel];
            float sourceZ = viewZImage[source];
            float difference = abs(sourceZ - viewZ) / min(-sourceZ, -viewZ);
            if (difference < nearestDifference)
            {
                nearest = value;
                nearestDifference = difference;
            }

            float2 tent = max(1 - abs(float2(source) - float2(pixel)) / (UPSAMPLE_RADIUS * VOLUMETRIC_DIVISOR), 0);
            float closeness = difference / DEPTH_TOLERANCE;
            float weight = tent.x * tent.y * exp(-closeness * closeness);
            sum += value * weight;
            weightSum += weight;
        }
    }
    return weightSum > 0.02 ? sum / weightSum : nearest;
}

// Everything between the camera and the surface, from back to front.
float3 throughAir(uint2 pixel, float3 background, float4 volumetrics)
{
    float3 direction = cameraRay(pixel);
    bool sky = isSky(albedoImage[pixel].a);
    float skyLight = sky ? 1 : surfaceMetaImage[pixel].b;
    float distance = rayDistance(direction, viewZImage[pixel]);
    float3 transmission = translucentMulImage[pixel].rgb;
    float4 translucent = translucentAddImage[pixel];

    bool hasTranslucent = translucent.a > 0;
    // Under water, what lies behind the next translucent surface is usually air.
    bool leavesWater = frame.cameraMedium == MEDIUM_WATER && hasTranslucent;
    Fog all = fogAlong(direction, leavesWater ? translucent.a : distance, skyLight, sky);
    float3 color = background * all.transmittance + all.light;
    if (hasTranslucent)
    {
        // The fog in front of the translucent surface is a part of the whole.
        Fog front = fogAlong(direction, translucent.a, skyLight, false);
        color = max(color - front.light, 0) * transmission + translucent.rgb * front.transmittance + front.light;
    }

    float frontShare = hasTranslucent ? saturate(translucent.a / min(distance, VOLUMETRIC_RANGE)) : 1;
    return color * volumetrics.a + volumetrics.rgb * lerp(transmission, 1, frontShare);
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

float3 debugColor(uint2 pixel, float3 finalColor, float4 volumetrics)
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
    case DEBUG_VOLUMETRICS:
        return toDisplay(volumetrics.rgb);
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

    float4 volumetrics = upsampledVolumetrics(pixel);
    float3 finalColor = toDisplay(throughAir(pixel, opaqueColor(pixel), volumetrics)) + dither(pixel);
    colorOutput[pixel] = float4(finalColor, 1);

    if (frame.debugView != DEBUG_NONE)
        debugOutput[pixel] = float4(debugColor(pixel, finalColor, volumetrics), 1);
}
