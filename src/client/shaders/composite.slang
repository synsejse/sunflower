// Lights the G-buffer and blends fog, the translucent layer and the volumetrics over it. The result is linear light for
// PostProcessPass. Debug views are already mapped to the display, as they skip that. Traces nothing.
import atmosphere;
import brdf;
import clouds;
import color;
import fog;
import foliage;
import frame;
import lighting;
import lights;
import material_response;
import night_sky;
import noise;
import sky;
import surface;
import weather;

// The order of CompositePass.INPUTS.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(6, 1)]] Texture2D<float4> translucentMulImage;
[[vk::binding(7, 1)]] Texture2D<float4> sunShadowImage;
[[vk::binding(8, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(9, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(10, 1)]] Texture2D<float4> specularImage;
// Both at half resolution, see volumetric.slang. Only valid with one of its settings on.
[[vk::binding(11, 1)]] Texture2D<float4> volumetricsImage;
[[vk::binding(12, 1)]] Texture2D<float4> lightFogImage;
// --- Milestone #4 ---
[[vk::binding(13, 1)]] Texture2D<float4> emissionImage;
[[vk::binding(14, 1)]] Texture2D<float4> materialImage;
// ---
// Last frame's colorOutput, bilinear.
[[vk::binding(15, 1)]] Sampler2D<float4> prevColor;
[[vk::binding(16, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> colorOutput;
// Kept apart from colorOutput, which next frame compares itself to.
[[vk::binding(17, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;
// Binding 18 is in weather.slang.

// The sun's reflection on a smooth surface would be brighter than the sun as the sky shows it.
static const float MAX_SUN_HIGHLIGHT = 12;
static const float SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ = 0.004;
// How much two depths may differ, relative to the nearer one, to count as the same surface.
static const float DEPTH_TOLERANCE = 0.06;
// In texels of the volumetrics.
static const int UPSAMPLE_RADIUS = 3;
static const float LIGHT_FOG_STRENGTH = 0.65;
// What water takes out of everything that is seen through it.
static const float3 UNDERWATER_TINT = float3(0.80, 0.87, 0.97);
static const float3 DEBUG_SKY = 0.05;
static const float3 DEBUG_OUT_OF_BOUNDS = float3(1, 0, 1);

float3 toDisplay(float3 color)
{
    return tonemap(color * frame.exposure);
}

// --- Milestone #4 ---
// Lays highlight and reflection over a surface with Integrated PBR+. `lit` is everything else it shows, linear.
float3 glossyColor(uint2 pixel, VisibleSurface surface, float3 lit)
{
    MaterialResponse material = MaterialResponse(materialImage[pixel]);
    float3 color = linearToGamma(lit);
    if (frame.specularReflections != 0)
        color += material.highlight(surface.normal, surface.geometricNormal, surface.view) * sunShadowImage[pixel].rgb;
    if ((frame.specularReflections | frame.emissiveLights) == 0)
        return gammaToLinear(color);

    float reflectance = material.reflectance(saturate(dot(surface.normal, surface.view)));
    float3 reflection = linearToGamma(specularImage[pixel].rgb) * material.reflectionTint();
    // Without reflection rays there are only the highlights of emissive blocks, which don't replace anything.
    float remaining = frame.specularReflections != 0 ? 1 - reflectance : 1;
    return gammaToLinear(color * remaining + reflection * reflectance);
}
// ---
// `albedo` as in the image.
float3 litColor(uint2 pixel, float4 albedo)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float3 sunVisibility = sunShadowImage[pixel].rgb;
    float3 sun = directRadiance() * sunVisibility;
    // --- Milestone #7 ---
    float distance = length(surface.position);
    bool isFoliage = surface.foliage != FOLIAGE_NONE;
    // Plants are matte.
    bool isMatte = isPlant(surface.foliage);
    // --- Milestone #7 end ---
    bool hasHighlights = !isMatte && (frame.specularReflections | frame.emissiveLights) != 0;

    // --- Milestone #7 ---
    float3 direct = isFoliage
        ? foliageSunlight(surface.foliage, surface.normal, distance) * sunVisibility
        : sun * directCosine(surface.normal);
    // --- Milestone #7 end ---
    float3 diffuse = direct + minLight(surface.skyLight)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (frame.diffuseGi == 0)
        diffuse += ambientIllumination(surface.normal, surface.skyLight);
    if ((frame.diffuseGi | frame.emissiveLights) != 0)
        diffuse += diffuseImage[pixel].rgb;

    float3 color;
    // --- Milestone #4 ---
    if (frame.hasMaterials(MATERIALS_INTEGRATED_PBR) && !isMatte)
    {
        color = glossyColor(pixel, surface, srgbToLinear(albedo.rgb) * diffuse + emissionImage[pixel].rgb);
    }
    else
    {
        float reflectance = 0;
        float3 specular = 0;
        if (hasHighlights)
        {
            reflectance = specularReflectance(saturate(dot(surface.normal, surface.view)), surface.roughness);
            specular = specularImage[pixel].rgb * reflectance;
        }
        if (frame.specularReflections != 0 && !isMatte)
        {
            // The End's light has no disc that reflection rays could show.
            float share = frame.dimension == DIM_OVERWORLD ? 1 - mirrorShare(surface.roughness) : 1;
            // As wide as the sun's disc at least.
            float roughness = sqrt(surface.roughness * surface.roughness + SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ);
            specular += sun * share * highlightStrength()
                * min(specularResponse(surface.normal, surface.view, frame.lightDirection, roughness), MAX_SUN_HIGHLIGHT);
        }
        color = srgbToLinear(albedo.rgb) * diffuse * (1 - reflectance) + specular + emissionImage[pixel].rgb;
    }
    // --- Milestone #7 ---
    return isFoliage
        ? addTransmittedLight(color, surface.foliage, surface.view, distance, sunVisibility)
        : color;
    // --- Milestone #7 end ---
}

float3 opaqueColor(uint2 pixel)
{
    float4 albedo = albedoImage[pixel];
    if (isSky(albedo.a))
        return gammaToLinear(skyWithDisc(normalize(cameraRay(pixel) + refractionImage[pixel].xyz),
            spatiotemporalNoise(pixel, frame.frameIndex).x));

    return isLit(albedo.a) ? litColor(pixel, albedo) : srgbToLinear(albedo.rgb);
}

// What lies in the air in front of a pixel.
struct Volumetrics
{
    // Lightshafts or beams, linear. In the Nether the storm, gamma-encoded.
    float3 light;
    // How much the storm lets through, 1 without one.
    float transmittance;
    // The glow around emissive blocks, gamma-encoded.
    float3 lightFog;
};

// The volumetrics at a pixel, from the texels around it. Only those at about the same depth count, so that they end
// where a surface does. The four nearest ones would do, but each is the result of random samples.
Volumetrics upsampledVolumetrics(uint2 pixel)
{
    if ((frame.volumetricLight | frame.coloredLightFog) == 0)
        return { 0, 1, 0 };

    float viewZ = viewZImage[pixel];
    int2 size = int2((frame.size + VOLUMETRIC_DIVISOR - 1) / VOLUMETRIC_DIVISOR);
    int2 corner = int2(pixel / VOLUMETRIC_DIVISOR) - (UPSAMPLE_RADIUS - 1);
    float4 volumetricsSum = 0;
    float3 lightFogSum = 0;
    float weightSum = 0;
    int2 nearest = 0;
    float nearestDifference = 1e30;
    for (int y = 0; y < 2 * UPSAMPLE_RADIUS; y++)
    {
        for (int x = 0; x < 2 * UPSAMPLE_RADIUS; x++)
        {
            int2 texel = clamp(corner + int2(x, y), 0, size - 1);
            int2 source = texel * int(VOLUMETRIC_DIVISOR);
            float sourceZ = viewZImage[source];
            float difference = abs(sourceZ - viewZ) / min(-sourceZ, -viewZ);
            if (difference < nearestDifference)
            {
                nearest = texel;
                nearestDifference = difference;
            }

            float2 tent = max(1 - abs(float2(source) - float2(pixel)) / (UPSAMPLE_RADIUS * VOLUMETRIC_DIVISOR), 0);
            float closeness = difference / DEPTH_TOLERANCE;
            float weight = tent.x * tent.y * exp(-closeness * closeness);
            volumetricsSum += volumetricsImage[texel] * weight;
            lightFogSum += lightFogImage[texel].rgb * weight;
            weightSum += weight;
        }
    }

    bool hasNeighbours = weightSum > 0.02;
    float4 volumetrics = hasNeighbours ? volumetricsSum / weightSum : volumetricsImage[nearest];
    float3 lightFog = hasNeighbours ? lightFogSum / weightSum : lightFogImage[nearest].rgb;
    // Only now, as the root of a noisy value would be too dark.
    return { volumetrics.rgb, volumetrics.a, pow(max(lightFog, 0), 0.25) };
}

// Daylight outshines the glow around lights.
float lightFogStrength()
{
    float strength = LIGHT_FOG_STRENGTH * frame.volumetricIntensity;
    if (frame.dimension == DIM_OVERWORLD)
        strength *= 0.2 + 0.6 * (1 - frame.cameraSkyLight * frame.sunFactor * (1 - frame.rainFactor));
    return strength;
}

// --- Milestone #6 ---
// The clouds in front of a pixel's surface or sky. None show through what fogs up the whole view.
Clouds cloudsBefore(uint2 pixel, float3 direction, float distance, bool hasTranslucent)
{
    bool seesOut = frame.cameraMedium == MEDIUM_AIR || frame.cameraMedium == MEDIUM_WATER && hasTranslucent;
    if (frame.clouds == 0 || !seesOut)
        return { 0, 1, 0 };

    bool sky = isSky(albedoImage[pixel].a);
    float border = frame.fog != 0 ? borderOpacity(direction * distance) : 0;
    float noise = spatiotemporalNoise(pixel, frame.frameIndex).x;
    Clouds clouds = evaluateClouds(direction, distance, sky ? 1 : border, noise);

    // Storms blow below them.
    Fog storm = { 0, 1 };
    if (frame.fog != 0)
        addStormHaze(storm, direction, distance, sky);
    clouds.light = clouds.light * storm.transmittance + storm.light * (1 - clouds.transmittance);
    return clouds;
}
// --- End of milestone #6 ---

// Everything between the camera and the surface, from back to front. `background` and the result are linear, but all of
// this is mixed gamma-encoded, as Complementary Shaders does. Its fog would be far too bright otherwise.
float3 throughAir(uint2 pixel, float3 background, Volumetrics volumetrics)
{
    float3 direction = cameraRay(pixel);
    float distance = rayDistance(direction, viewZImage[pixel]);
    float4 translucent = translucentAddImage[pixel];
    bool hasTranslucent = translucent.a > 0;

    Fog all = isSky(albedoImage[pixel].a)
        ? fogBeforeSky(direction, distance, hasTranslucent)
        : fogAlong(direction, distance);
    float3 color = linearToGamma(background) * all.transmittance + all.light;
    // Milestone #6
    Clouds clouds = cloudsBefore(pixel, direction, distance, hasTranslucent);
    bool cloudsInFront = hasTranslucent && clouds.distance < translucent.a;
    if (!cloudsInFront)
        color = color * clouds.transmittance + clouds.light;
    // --- Milestone #3 ---
    // Translucent surfaces come with the fog in front of them, which covers the surface behind them already.
    color = color * translucentMulImage[pixel].a + translucent.rgb;
    if (cloudsInFront)
        color = color * clouds.transmittance + clouds.light;

    // --- Milestone #8 ---
    float3 transmission = translucentMulImage[pixel].rgb;
    color += rainbow(direction, distance, translucent.a, transmission,
        spatiotemporalNoise(pixel, frame.frameIndex).x) * clouds.transmittance;
    // --- End of milestone #8 ---

    bool isStorm = frame.dimension == DIM_NETHER;
    if (isStorm)
        color = color * volumetrics.transmittance + volumetrics.light;
    float3 light = isStorm ? 0 : volumetrics.light;
    float3 lightFog = volumetrics.lightFog;
    if (frame.cameraMedium == MEDIUM_WATER)
    {
        color *= UNDERWATER_TINT * 0.85;
        light *= squared(UNDERWATER_TINT * 0.55);
        lightFog *= UNDERWATER_TINT;
    }

    float strength = lightFogStrength();
    color /= 1 + squared(luma(lightFog)) * strength * 2;
    lightFog *= strength * 0.5;
    color += lightFog;
    // --- Milestone #8 ---
    color = throughWeather(color, direction, distance, translucent.a, transmission, lightFog);
    // --- End of milestone #8 ---
    return gammaToLinear(color) + light;
}

// Black where last frame's image, moved along the motion vectors, matches this one.
float3 reprojectionError(uint2 pixel, float3 finalColor)
{
    if (frame.hasHistory == 0)
        return 0;

    float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
    if (any(prevUv < 0) || any(prevUv > 1))
        return DEBUG_OUT_OF_BOUNDS;

    return abs(toDisplay(prevColor.SampleLevel(prevUv, 0).rgb) - finalColor) * 4;
}

float3 debugColor(uint2 pixel, float3 finalColor, Volumetrics volumetrics)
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
        return sky ? 0.2 : sunShadowImage[pixel].rgb;
    case DEBUG_RESTIR_DI:
        return frame.emissiveLights != 0 ? toDisplay(emissiveDiffuseImage[pixel].rgb) : 0;
    case DEBUG_DIFFUSE_GI:
        return (frame.diffuseGi | frame.emissiveLights) != 0 ? toDisplay(diffuseImage[pixel].rgb) : 0;
    case DEBUG_SPECULAR_GI:
        return (frame.specularReflections | frame.emissiveLights) != 0
            ? toDisplay(specularImage[pixel].rgb)
            : 0;
    case DEBUG_VOLUMETRICS:
        return frame.dimension == DIM_NETHER
            ? volumetrics.light + volumetrics.lightFog * lightFogStrength() * 0.5
            : toDisplay(volumetrics.light + gammaToLinear(volumetrics.lightFog * lightFogStrength() * 0.5));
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

    Volumetrics volumetrics = upsampledVolumetrics(pixel);
    float3 color = storableLight(throughAir(pixel, opaqueColor(pixel), volumetrics));
    colorOutput[pixel] = float4(color, 1);

    if (frame.debugView != DEBUG_NONE)
        debugOutput[pixel] = float4(debugColor(pixel, toDisplay(color), volumetrics), 1);
}
