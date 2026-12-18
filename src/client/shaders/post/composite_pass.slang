// Lights the G-buffer and blends fog, the translucent layer and the volumetrics over it. The result is linear light for
// PostProcessPass. Debug views are already mapped to the display, as they skip that. Traces nothing.
import air.air_layer;
import air.fog;
import air.weather;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import foliage.foliage;
import lighting.emissive.light_grid;
import lighting.radiance_cache.radiance_cache;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;
import material.brdf;
import material.material_response;
import sky.atmosphere;
import sky.cloud_history;
import sky.clouds;
import sky.night_sky;
import sky.sky;

// The order of CompositePass.INPUTS.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(6, 1)]] Texture2D<float4> translucentMulImage;
[[vk::binding(7, 1)]] Texture2D<float4> sunShadowImage;
[[vk::binding(8, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(9, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(10, 1)]] Texture2D<float4> specularImage;
// Both at half resolution, see volumetric_pass.slang. Only valid with one of its settings on.
[[vk::binding(11, 1)]] Texture2D<float4> volumetricsImage;
[[vk::binding(12, 1)]] Texture2D<float4> lightFogImage;
[[vk::binding(13, 1)]] Texture2D<float4> emissionImage;
[[vk::binding(14, 1)]] Texture2D<float4> materialImage;
// Only valid with Feature.Clouds, see camera_clouds_pass.slang.
[[vk::binding(15, 1)]] Texture2D<float4> cloudsImage;
[[vk::binding(16, 1)]] Texture2D<uint> cloudRecordImage;
// Only for its debug view, and only valid with Kept.LightConfidence, see light_confidence_pass.slang.
[[vk::binding(17, 1)]] Texture2D<float> lightConfidenceImage;
// Last frame's colorOutput, bilinear.
[[vk::binding(18, 1)]] Sampler2D<float4> prevColor;
[[vk::binding(19, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> colorOutput;
// Kept apart from colorOutput, which next frame compares itself to.
[[vk::binding(20, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;
// Binding 21 is in weather.slang.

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
static const float3 DEBUG_UNKNOWN = float3(1, 0, 1);

struct Pixel
{
    uint2 texel;
    // As in the image.
    float4 albedo;
    float3 direction;
    // MAX_DISTANCE in the sky.
    float distance;
    float noise;

    __init(uint2 texel)
    {
        this.texel = texel;
        albedo = albedoImage[texel];
        direction = cameraRay(texel);
        distance = rayDistance(direction, viewZImage[texel]);
        noise = spatiotemporalNoise(texel, frame.frameIndex).x;
    }

    bool isSky()
    {
        return ::isSky(albedo.a);
    }
};

// What lies in the air in front of a pixel.
struct Volumetrics
{
    // The Nether's.
    AirLayer storm = AirLayer();
    // Lightshafts or beams, linear.
    float3 shafts = 0;
    // The glow around emissive blocks, gamma-encoded.
    float3 lightFog = 0;
};

float3 toDisplay(float3 color)
{
    return tonemap(color * frame.exposure);
}

// Lays highlight and reflection over a surface with Integrated PBR+. `lit` is everything else it shows, linear.
float3 glossyColor(uint2 pixel, VisibleSurface surface, float3 lit)
{
    MaterialResponse material = MaterialResponse(materialImage[pixel]);
    float3 color = linearToGamma(lit);
    if (frame.has(Feature::SpecularReflections))
        color += material.highlight(surface.normal, surface.geometricNormal, surface.view) * shownSunVisibility(sunShadowImage[pixel]);
    if (!frame.has(Feature::SpecularReflections | Feature::EmissiveLights))
        return gammaToLinear(color);

    float reflectance = material.reflectance(saturate(dot(surface.normal, surface.view)));
    float3 reflection = linearToGamma(specularImage[pixel].rgb) * material.reflectionTint();
    // Without reflection rays there are only the highlights of emissive blocks, which don't replace anything.
    float remaining = frame.has(Feature::SpecularReflections) ? 1 - reflectance : 1;
    return gammaToLinear(color * remaining + reflection * reflectance);
}

// The same without it: every surface is as glossy as its roughness makes it.
float3 plainColor(uint2 pixel, VisibleSurface surface, float3 lit, float3 sunVisibility)
{
    float3 color = lit;
    if (frame.has(Feature::SpecularReflections | Feature::EmissiveLights))
    {
        float reflectance = specularReflectance(saturate(dot(surface.normal, surface.view)), surface.roughness);
        color = lit * (1 - reflectance) + specularImage[pixel].rgb * reflectance;
    }
    if (!frame.has(Feature::SpecularReflections))
        return color;

    // The End's light has no disc that reflection rays could show.
    float share = frame.dimension == Dimension::Overworld ? 1 - mirrorShare(surface.roughness) : 1;
    // As wide as the sun's disc at least.
    float roughness = sqrt(surface.roughness * surface.roughness + SUN_HIGHLIGHT_MIN_ROUGHNESS_SQ);
    float response = specularResponse(surface.normal, surface.view, frame.lightDirection, roughness);
    return color + directRadiance() * sunVisibility * share * highlightStrength() * min(response, MAX_SUN_HIGHLIGHT);
}

// `srgbAlbedo` is the surface's own color.
float3 litColor(uint2 pixel, float3 srgbAlbedo)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    float3 sunVisibility = shownSunVisibility(sunShadowImage[pixel]);
    float distance = length(surface.position);

    float3 diffuse = sunlightOn(surface.foliage, surface.normal, distance) * sunVisibility + minLight(surface.skyLight)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (!frame.has(Feature::DiffuseGi))
        diffuse += ambientIllumination(surface.normal, surface.skyLight);
    float3 albedo = srgbToLinear(srgbAlbedo);
    float3 emission = emissionImage[pixel].rgb;
    float3 tracedLight = surface.isHand ? heldLightOnHand(surface.normal) : 0;
    if (frame.has(Feature::DiffuseGi | Feature::EmissiveLights))
        tracedLight += diffuseImage[pixel].rgb;
    diffuse += tracedLight * shareBesideGlow(emission, albedo);

    float3 lit = albedo * diffuse;
    float3 color;
    if (isPlant(surface.foliage))
        color = lit + emission;
    else if (frame.has(Feature::IntegratedPbr))
        color = glossyColor(pixel, surface, lit + emission);
    else
        color = plainColor(pixel, surface, lit, sunVisibility) + emission;
    return addTransmittedLight(color, surface.foliage, surface.view, distance, sunVisibility);
}

// `aurora` is what the sky shows of it.
float3 opaqueColor(Pixel pixel, float3 aurora)
{
    if (pixel.isSky())
        return gammaToLinear(skyWithDisc(normalize(pixel.direction + refractionImage[pixel.texel].xyz), aurora));

    return isLit(pixel.albedo.a) ? litColor(pixel.texel, pixel.albedo.rgb) : srgbToLinear(pixel.albedo.rgb);
}

// The volumetrics at a pixel, from the texels around it. Only those at about the same depth count, so that they end
// where a surface does. The four nearest ones would do, but each is the result of random samples.
Volumetrics upsampledVolumetrics(uint2 pixel)
{
    Volumetrics result = {};
    if (!frame.has(Feature::VolumetricLight | Feature::ColoredLightFog))
        return result;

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
    if (frame.dimension == Dimension::Nether)
        result.storm = AirLayer(volumetrics.rgb, volumetrics.a);
    else
        result.shafts = volumetrics.rgb;
    // Only now, as the root of a noisy value would be too dark.
    result.lightFog = pow(max(lightFog, 0), 0.25);
    return result;
}

// Daylight outshines the glow around lights.
float lightFogStrength()
{
    float strength = LIGHT_FOG_STRENGTH * frame.volumetricIntensity;
    if (frame.dimension == Dimension::Overworld)
        strength *= 0.2 + 0.6 * (1 - frame.cameraSkyLight * frame.sunFactor * (1 - frame.rainFactor));
    return strength;
}

// The clouds in front of a pixel's surface or sky. None show through what fogs up the whole view.
CloudLayer cloudsIn(Pixel pixel, bool hasTranslucent, float3 aurora)
{
    bool seesOut = frame.cameraMedium == Medium::Air || frame.cameraMedium == Medium::Water && hasTranslucent;
    if (!frame.has(Feature::Clouds) || !seesOut)
        return CloudLayer.none();

    CloudLayer clouds = loadClouds(cloudsImage[pixel.texel], cloudRecordImage[pixel.texel]);
    clouds.applyBlindness();
    clouds.addAurora(aurora);

    // Storms blow below them.
    AirLayer storm = AirLayer();
    if (frame.has(Feature::Fog))
        addStormHaze(storm, pixel.direction, pixel.distance, pixel.isSky());
    clouds.air.light = clouds.air.light * storm.transmittance + storm.light * (1 - clouds.air.transmittance);
    return clouds;
}

// Everything between the camera and the surface, from back to front. `background` and the result are linear.
float3 throughAir(Pixel pixel, float3 background, Volumetrics volumetrics, float3 aurora)
{
    float3 direction = pixel.direction;
    float distance = pixel.distance;
    float4 translucentAdd = translucentAddImage[pixel.texel];
    float4 translucentMul = translucentMulImage[pixel.texel];
    float translucentDistance = translucentAdd.a;
    float3 transmission = translucentMul.rgb;
    bool hasTranslucent = translucentDistance > 0;

    AirLayer fog = pixel.isSky()
        ? fogBeforeSky(direction, distance, hasTranslucent)
        : fogAlong(direction, distance);
    // Comes with the fog in front of it, which covers the surface behind it already.
    AirLayer translucent = AirLayer(translucentAdd.rgb, translucentMul.a);
    CloudLayer clouds = cloudsIn(pixel, hasTranslucent, aurora);
    bool cloudsInFront = hasTranslucent && clouds.distance < translucentDistance;

    float3 color = fog.over(linearToGamma(background));
    color = cloudsInFront
        ? clouds.air.over(translucent.over(color))
        : translucent.over(clouds.air.over(color));
    color += rainbow(direction, distance, translucentDistance, transmission, pixel.noise) * clouds.air.transmittance;
    color = volumetrics.storm.over(color);

    float3 shafts = volumetrics.shafts;
    float3 lightFog = volumetrics.lightFog;
    if (frame.cameraMedium == Medium::Water)
    {
        color *= UNDERWATER_TINT * 0.85;
        shafts *= pow2(UNDERWATER_TINT * 0.55);
        lightFog *= UNDERWATER_TINT;
    }

    float strength = lightFogStrength();
    color /= 1 + pow2(luma(lightFog)) * strength * 2;
    lightFog *= strength * 0.5;
    color += lightFog;
    color = throughWeather(color, direction, distance, translucentDistance, transmission, lightFog);
    return gammaToLinear(color) + shafts;
}

// Black where last frame's image, moved along the motion vectors, matches this one.
float3 reprojectionError(uint2 pixel, float3 finalColor)
{
    if (!frame.has(Feature::History))
        return 0;

    float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
    if (any(prevUv < 0) || any(prevUv > 1))
        return DEBUG_UNKNOWN;

    return abs(toDisplay(prevColor.SampleLevel(prevUv, 0).rgb) - finalColor) * 4;
}

// The light that the radiance cache knows of at a pixel. Magenta where rays would still have to find it.
float3 cachedLightAt(uint2 pixel)
{
    if (!frame.has(Feature::RadianceCache))
        return 0;

    VisibleSurface surface = loadVisibleSurface(pixel);
    CachedLight cached = CacheCell(surface.position, surface.geometricNormal, surface.foliage).load();
    return cached.isWarm() ? toDisplay(cached.total()) : DEBUG_UNKNOWN;
}

float3 debugColor(Pixel pixel, float3 finalColor, Volumetrics volumetrics)
{
    uint2 texel = pixel.texel;
    bool sky = pixel.isSky();
    switch (frame.debugView)
    {
    case DebugView::Albedo:
        return sky ? DEBUG_SKY : pixel.albedo.rgb;
    case DebugView::Normals:
        return sky ? DEBUG_SKY : normalRoughnessImage[texel].xyz * 0.5 + 0.5;
    case DebugView::ViewZ:
        return sky ? 0 : 1 / (1 + abs(viewZImage[texel]) * 0.04);
    case DebugView::MotionVectors:
    {
        float4 motion = motionVectorImage[texel];
        return float3(abs(motion.xy) * 40, motion.w > 0.5 ? 0.35 : 0);
    }
    case DebugView::MotionReprojection:
        return reprojectionError(texel, finalColor);
    case DebugView::SunShadow:
        return sky ? 0.2 : shownSunVisibility(sunShadowImage[texel]);
    case DebugView::RestirDi:
        return frame.has(Feature::EmissiveLights) ? toDisplay(emissiveDiffuseImage[texel].rgb) : 0;
    case DebugView::DiffuseGi:
        return frame.has(Feature::DiffuseGi | Feature::EmissiveLights) ? toDisplay(diffuseImage[texel].rgb) : 0;
    case DebugView::SpecularGi:
        return frame.has(Feature::SpecularReflections | Feature::EmissiveLights)
            ? toDisplay(specularImage[texel].rgb)
            : 0;
    case DebugView::Volumetrics:
        float3 lightFog = volumetrics.lightFog * lightFogStrength() * 0.5;
        return frame.dimension == Dimension::Nether
            ? volumetrics.storm.light + lightFog
            : toDisplay(volumetrics.shafts + gammaToLinear(lightFog));
    case DebugView::RadianceCache:
        return sky ? DEBUG_SKY : cachedLightAt(texel);
    case DebugView::LightChange:
    {
        uint2 cells;
        lightConfidenceImage.GetDimensions(cells.x, cells.y);
        // One frame late in telling whether there is any, which no one sees.
        return frame.has(Kept::LightConfidence)
            ? lightConfidenceImage[min(texel * cells / frame.size, cells - 1)]
            : DEBUG_UNKNOWN;
    }
    default:
        return finalColor;
    }
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    if (any(texel >= frame.size))
        return;

    Pixel pixel = Pixel(texel);
    Volumetrics volumetrics = upsampledVolumetrics(texel);
    float3 aurora = pixel.isSky() ? auroraBorealis(pixel.direction, pixel.noise, AURORA_STEPS) : 0;
    float3 color = storableLight(throughAir(pixel, opaqueColor(pixel, aurora), volumetrics, aurora));
    colorOutput[texel] = float4(color, 1);

    if (frame.debugView != DebugView::None)
        debugOutput[texel] = float4(debugColor(pixel, toDisplay(color), volumetrics), 1);
}
