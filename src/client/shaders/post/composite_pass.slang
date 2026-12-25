// Lights the G-buffer and blends fog, the translucent layer and the volumetrics over it. The result is linear light for
// PostProcessPass. Debug views are already mapped to the display, as they skip that. Traces nothing.
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import lighting.face_light;
import lighting.lit_surface;
import lighting.relief_light;
import lighting.shown_light;
import lighting.sun.sun_visibility;
import material.brdf;
import sky.atmosphere;
import sky.celestial;
import sky.cloud_history;
import sky.clouds;
import sky.night_sky;
import sky.sky;

// The order of CompositePass.INPUTS. For the debug views of noisy light, CompositePass leaves the sun shadow and both
// kinds of light as they were traced, where they are otherwise what the denoisers have made of them.
[[vk::binding(5, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(6, 1)]] Texture2D<float> translucentMulImage;
[[vk::binding(7, 1)]] Texture2D<float4> sunShadowImage;
[[vk::binding(8, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(9, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(10, 1)]] Texture2D<float4> specularImage;
// Both at half resolution, see volumetric_pass.slang. Only valid with one of its settings on.
[[vk::binding(11, 1)]] Texture2D<float4> volumetricsImage;
[[vk::binding(12, 1)]] Texture2D<float4> lightFogImage;
[[vk::binding(13, 1)]] Texture2D<float4> emissionImage;
[[vk::binding(14, 1)]] Texture2D<float2> materialImage;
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
[[vk::binding(21, 1)]] Texture2D<float4> pictureMotion;
// Only valid with Feature.SmoothRelief, see relief_light.slang.
[[vk::binding(22, 1)]] Texture2D<float4> directionImage;
// What mods draw behind the terrain of the End, gamma-encoded, see ModSky.java. Only valid with `showsModSky`.
[[vk::binding(23, 1)]] Sampler2D<float4> modSky;

struct Constants
{
    bool showsModSky;
};
[[vk::push_constant]] ConstantBuffer<Constants> constants;

// How much two depths may differ, relative to the nearer one, to count as the same surface.
static const float DEPTH_TOLERANCE = 0.06;
// The same for the shares of light that water, glass and the like in front of them let through.
static const float TRANSMISSION_TOLERANCE = 0.15;
// In texels of the volumetrics.
static const int UPSAMPLE_RADIUS = 3;
// Of what mods draw as stars, as a share of the picture's height.
static const float STAR_SHARE = 0.012;
static const float3 DEBUG_SKY = 0.05;
static const float3 DEBUG_UNKNOWN = float3(1, 0, 1);
// Water moves what is behind it by a fraction of a block, which would be too dark to see.
static const float DEBUG_REFRACTION_SCALE = 4;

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

// `srgbAlbedo` is the surface's own color.
float3 litColor(uint2 pixel, float3 srgbAlbedo)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    FaceLight faceLight = FaceLight(pixel, surface);
    FoundLight light;
    // Sharp shadows come from this frame alone.
    light.sunVisibility = shownSunVisibility(frame.sunRadius > 0
        ? faceLight.read(sunShadowImage) : sunShadowImage[pixel]);
    light.diffuse = frame.has(Feature::DiffuseGi | Feature::EmissiveLights)
        ? shownDiffuseLight(faceLight.read(diffuseImage).rgb) : 0;
    light.reflection = frame.has(Feature::SpecularReflections | Feature::EmissiveLights)
        ? faceLight.read(specularImage).rgb : 0;
    float2 material = materialImage[pixel];
    Gloss gloss = { material.x, material.y };

    if (surface.isLitFlat())
    {
        float3 relief = loadReliefNormal(pixel, surface);
        light.diffuse = lightOnRelief(light.diffuse, faceLight.read(directionImage).xyz, surface.normal, relief);
        surface.normal = relief;
    }
    light.sunVisibility *= surface.shareFrom(frame.lightDirection);
    return litSurface(surface, srgbAlbedo, emissionImage[pixel].rgb, gloss, light);
}

// Where the mod's sky is in this direction. It was drawn with the jitter of the camera rays.
float2 modSkyUv(float3 direction)
{
    return clipUv(mul(frame.worldToClip, float4(frame.eye + direction, 1))) - frame.jitter;
}

// Without its stars, which are smaller than the gaps between these samples.
float3 modSkyBetweenStars(float3 direction)
{
    static const float2 CORNERS[4] = { float2(-1, -1), float2(1, -1), float2(-1, 1), float2(1, 1) };
    float2 uv = modSkyUv(direction);
    float2 spacing = STAR_SHARE * float2(float(frame.size.y) / frame.size.x, 1);
    float3 color = 1;
    for (uint i = 0; i < 4; i++)
        color = min(color, modSky.SampleLevel(uv + CORNERS[i] * spacing, 0).rgb);
    return color;
}

// `aurora` is what the sky shows of it.
float3 skyBehind(Pixel pixel, float3 aurora)
{
    float3 direction = normalize(pixel.direction + refractionAt(pixel.texel, true).xyz);
    if (!constants.showsModSky)
        return gammaToLinear(skyWithDisc(direction, aurora));

    return gammaToLinear(modSky.SampleLevel(modSkyUv(direction), 0).rgb + endFlash(direction));
}

float3 opaqueColor(Pixel pixel, float3 aurora)
{
    if (pixel.isSky())
        return skyBehind(pixel, aurora);

    if (isLit(pixel.albedo.a))
        return litColor(pixel.texel, pixel.albedo.rgb);
    return srgbToLinear(pixel.albedo.rgb) + emissionImage[pixel.texel].rgb;
}

// The volumetrics at a pixel, from the texels around it. Only those at about the same depth and behind about as much
// glass count, so that they end where a surface does. The four nearest ones would do, but each is the result of random
// samples.
Volumetrics upsampledVolumetrics(uint2 pixel)
{
    Volumetrics result = {};
    if (!frame.has(Feature::VolumetricLight | Feature::ColoredLightFog))
        return result;

    float viewZ = viewZImage[pixel];
    float transmission = translucentMulImage[pixel];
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
            float2 apart = float2(abs(sourceZ - viewZ) / min(-sourceZ, -viewZ) / DEPTH_TOLERANCE,
                (translucentMulImage[source] - transmission) / TRANSMISSION_TOLERANCE);
            float difference = dot(apart, apart);
            if (difference < nearestDifference)
            {
                nearest = texel;
                nearestDifference = difference;
            }

            float2 tent = max(1 - abs(float2(source) - float2(pixel)) / (UPSAMPLE_RADIUS * VOLUMETRIC_DIVISOR), 0);
            float weight = tent.x * tent.y * exp(-difference);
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
    result.lightFog = sqrt(lightFog);
    return result;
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

    // Fog lies and storms blow below them.
    AirLayer haze = AirLayer();
    if (frame.has(Feature::Fog))
        addSkyHaze(haze, pixel.direction, pixel.distance, pixel.isSky());
    haze.cover(bossFogColor(), bossFogOpacity(clouds.distance));
    clouds.air.light = clouds.air.light * haze.transmittance + haze.light * (1 - clouds.air.transmittance);
    return clouds;
}

// Everything between the camera and the surface, from back to front, except for the rain and snow of
// weather_pass.slang. `background` and the result are linear.
float3 throughAir(Pixel pixel, float3 background, Volumetrics volumetrics, float3 aurora)
{
    float3 direction = pixel.direction;
    float distance = pixel.distance;
    float4 translucentAdd = translucentAddImage[pixel.texel];
    float transmission = translucentMulImage[pixel.texel];
    float translucentDistance = translucentAdd.a;
    bool hasTranslucent = translucentDistance > 0;

    Optional<float3> sky = none;
    if (constants.showsModSky)
        sky = modSkyBetweenStars(direction);
    AirLayer fog = pixel.isSky()
        ? fogBeforeSky(direction, distance, hasTranslucent, sky)
        : fogAlong(direction, distance, sky);
    // Comes with the fog in front of it, which covers the surface behind it already.
    AirLayer translucent = AirLayer(translucentAdd.rgb, transmission);
    if (hasTranslucent && sky.hasValue)
    {
        // That fog had the color of Sunflower's own sky.
        translucent.light += (1 - transmission) * (fogAlong(direction, translucentDistance, sky).light
            - fogAlong(direction, translucentDistance).light);
    }
    CloudLayer clouds = cloudsIn(pixel, hasTranslucent, aurora);
    bool cloudsInFront = hasTranslucent && clouds.distance < translucentDistance;

    float3 color = fog.over(linearToGamma(background));
    color = cloudsInFront
        ? clouds.air.over(translucent.over(color))
        : translucent.over(clouds.air.over(color));
    color += rainbow(direction, distance, translucentDistance, transmission, pixel.noise)
        * lerp(1, clouds.air.transmittance, cloudsHideRainbow()) * (1 - bossFogOpacity(distance));
    color = volumetrics.storm.over(color);

    float3 shafts = volumetrics.shafts;
    float3 lightFog = volumetrics.lightFog;
    if (frame.cameraMedium == Medium::Water)
    {
        color = seenFromWater(color);
        shafts *= pow2(UNDERWATER_TINT * 0.55);
        lightFog *= UNDERWATER_TINT;
    }

    float strength = lightFogStrength();
    color /= 1 + pow2(luma(lightFog)) * strength * 2;
    color += shownLightFog(lightFog);
    return gammaToLinear(color) + shafts;
}

// Black where last frame's image, moved along the motion vectors, matches this one.
float3 reprojectionError(uint2 pixel, float3 finalColor)
{
    if (!frame.has(Feature::History))
        return 0;

    float2 prevUv = pixelUv(pixel) + pictureMotion[pixel].xy;
    if (!isOnScreen(prevUv))
        return DEBUG_UNKNOWN;

    return abs(toDisplay(prevColor.SampleLevel(prevUv, 0).rgb) - finalColor) * 4;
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
        return sky ? DEBUG_SKY : loadReliefNormal(texel, loadVisibleSurface(texel)) * 0.5 + 0.5;
    case DebugView::GeometricNormals:
        return sky ? DEBUG_SKY : loadVisibleSurface(texel).geometricNormal * 0.5 + 0.5;
    case DebugView::Roughness:
        return sky ? DEBUG_SKY : normalRoughnessImage[texel].w;
    case DebugView::Material:
        return sky ? DEBUG_SKY : float3(1 - normalRoughnessImage[texel].w, materialImage[texel]);
    case DebugView::Emission:
        return sky ? 0 : toDisplay(emissionImage[texel].rgb);
    case DebugView::LightLevels:
    {
        float4 meta = surfaceMetaImage[texel];
        return sky ? DEBUG_SKY : float3(meta.a, 0, meta.b);
    }
    case DebugView::ViewZ:
        return sky ? 0 : 1 / (1 + abs(viewZImage[texel]) * 0.04);
    case DebugView::MotionVectors:
    {
        float4 motion = pictureMotion[texel];
        return float3(abs(motion.xy) * 40, motion.w > 0.5 ? 0.35 : 0);
    }
    case DebugView::MotionReprojection:
        return reprojectionError(texel, finalColor);
    case DebugView::SunShadow:
        return sky ? 0.2 : shownSunVisibility(sunShadowImage[texel]);
    case DebugView::NoisySunShadow:
        return sky ? 0.2 : tracedSunVisibility(sunShadowImage[texel]);
    case DebugView::RestirDi:
        return frame.has(Feature::EmissiveLights) ? toDisplay(emissiveDiffuseImage[texel].rgb) : 0;
    case DebugView::DiffuseGi:
    case DebugView::NoisyDiffuse:
        return frame.has(Feature::DiffuseGi | Feature::EmissiveLights)
            ? toDisplay(shownDiffuseLight(diffuseImage[texel].rgb))
            : 0;
    case DebugView::SpecularGi:
    case DebugView::NoisySpecular:
        return frame.has(Feature::SpecularReflections | Feature::EmissiveLights)
            ? toDisplay(specularImage[texel].rgb)
            : 0;
    case DebugView::Translucent:
        // Gamma-encoded already, and black without a layer.
        return translucentAddImage[texel].rgb;
    case DebugView::Transmission:
        return translucentMulImage[texel];
    case DebugView::Refraction:
        return saturate(abs(refractionAt(texel, sky).xyz) * DEBUG_REFRACTION_SCALE);
    case DebugView::Volumetrics:
    {
        float3 lightFog = shownLightFog(volumetrics.lightFog);
        return frame.dimension == Dimension::Nether
            ? volumetrics.storm.light + lightFog
            : toDisplay(volumetrics.shafts + gammaToLinear(lightFog));
    }
    case DebugView::Clouds:
        return frame.has(Feature::Clouds) ? cloudsImage[texel].rgb : 0;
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

    // Extend the last traced color into the unused margin so bloom never sees a strip of artificial sky.
    Pixel pixel = Pixel(frame.tracedPixel(texel));
    Volumetrics volumetrics = upsampledVolumetrics(pixel.texel);
    float3 aurora = pixel.isSky() ? auroraBorealis(pixel.direction, pixel.noise, AURORA_STEPS) : 0;
    float3 color = storableLight(throughAir(pixel, opaqueColor(pixel, aurora), volumetrics, aurora));
    colorOutput[texel] = float4(color, 1);

    if (frame.debugView != DebugView::None)
        debugOutput[texel] = float4(debugColor(pixel, toDisplay(color), volumetrics), 1);
}
