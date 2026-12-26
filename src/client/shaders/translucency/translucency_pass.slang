// Finds all water, glass, particles and the like in front of each surface of the G-buffer, lights them, traces what
// they reflect, and lays them over each other. composite_pass.slang then puts the result over the surface.
//
// Only where the camera ray of the G-buffer pass has come by any, which it leaves in the alpha of translucentAddOutput.
//
// Gamma-encoded blending adapted from Complementary Shaders.
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.shown_light;
import lighting.surface_lighting;
import material.brdf;
import material.hit_material;
import material.portals;
import sky.atmosphere;
import sky.clouds;
import translucency.layer_light;
import translucency.reflection;
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.view_path;
import translucency.water_glass;

// As composite_pass.slang reads both: from the denoisers, if there are any.
[[vk::binding(5, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;
// Of layer_light_pass.slang and mirror_light_pass.slang, the light also from the denoisers.
[[vk::binding(7, 1)]] Texture2D<float4> layerLightImage;
[[vk::binding(8, 1)]] Texture2D<float4> layerNormalImage;
[[vk::binding(9, 1)]] Texture2D<float> layerDepthImage;
[[vk::binding(10, 1)]] Texture2D<float4> mirrorLightImage;
[[vk::binding(11, 1)]] Texture2D<float4> mirrorNormalImage;
[[vk::binding(12, 1)]] Texture2D<float> mirrorDepthImage;
[[vk::binding(13, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> translucentAddOutput;
[[vk::binding(14, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> translucentMulOutput;
// Target.PICTURE_MOTION. Lighting and NRD still need the opaque surface's motion and depth.
[[vk::binding(15, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> pictureMotionOutput;

// Less than this of a pixel isn't worth a ray.
static const float MIN_RAY_SHARE = 0.02;
static const float MIN_TRANSMITTANCE = 0.01;
// The sides of a waterfall that are closer to each other are lit about the same, and so is what is in a cloud of smoke.
static const float WATER_BODY_BLOCKS = 4;
static const float CLOUD_BLOCKS = 2;
// How far from the edge of the picture reflections start to take their light from it, as a share of its size.
static const float PICTURE_FADE = 0.05;
// What counts as the same surface there: the cosine between normals, and blocks between the planes.
static const float SAME_NORMAL = 0.95;
static const float SAME_PLANE = 0.02;

// The light on a surface that the camera sees somewhere else in the picture, free of noise and with sharp shadows.
// Alpha is 0 if it doesn't, and in between where that is about to end.
float4 lightInPicture(Surface surface)
{
    float2 uv = clipUv(mul(frame.worldToClip, float4(surface.position, 1)));
    float2 inside = min(uv, 1 - uv);
    float share = saturate(min(inside.x, inside.y) / PICTURE_FADE);
    if (share == 0)
        return 0;

    uint2 pixel = uint2(uv * frame.size);
    if (!isLit(albedoImage[pixel].a))
        return 0;

    VisibleSurface seen = loadVisibleSurface(pixel);
    float distance = dot(seen.position - surface.position, surface.geometricNormal);
    if (seen.foliage != surface.foliage || abs(distance) > SAME_PLANE
        || dot(seen.geometricNormal, surface.geometricNormal) < SAME_NORMAL)
        return 0;
    return float4(shownLight(seen, diffuseImage[pixel], sunShadowImage[pixel]), share);
}

// What layer_light_pass.slang has found, wherever the camera sees it.
struct TracedLayerLight : ILayerLight
{
    float4 on(Surface surface, float3 normal)
    {
        float4 vanilla = VanillaLayerLight().on(surface, normal);
        if (!frame.has(Feature::TranslucentLight))
            return vanilla;

        float nearbyBlocks = isWater(surface.translucentBlock) ? WATER_BODY_BLOCKS
            : surface.foliage == Foliage::Particle ? CLOUD_BLOCKS : 0;
        float4 traced = LightImage(layerLightImage, layerNormalImage, layerDepthImage)
            .around(surface.position, surface.geometricNormal, vanilla, nearbyBlocks);
        return float4(traced.rgb + heldLightThrough(surface), traced.a);
    }
};

// What a reflection in a layer shows of a surface, gamma-encoded.
float3 reflectedSurface(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, RayFootprint footprint,
                        Mirror mirror)
{
    ShadedHit shaded = ShadedHit(hit, direction, footprint);
    Surface surface = shaded.surface;
    float3 radiance = srgbToLinear(shaded.material.color);
    float3 emission = shaded.emission();
    if (!hit.hasFlag(FLAG_UNLIT))
    {
        // A few rays would be too noisy on something so clear, so the light comes from images that are smooth already.
        float4 seen = lightInPicture(surface);
        float3 light = seen.rgb;
        if (seen.a < 1)
        {
            float3 unseen = illumination(surface.normal, surface.skyLight, surface.blockLight);
            if (frame.has(Feature::TranslucentLight))
            {
                unseen = LightImage(mirrorLightImage, mirrorNormalImage, mirrorDepthImage).around(
                    mirror.imageOf(surface.position), reflect(surface.geometricNormal, mirror.normal),
                    float4(unseen, 0)).rgb;
            }
            float3 sun = sunlightOn(surface.foliage, surface.normal, surface.geometricNormal);
            if (any(sun > 0))
            {
                unseen += sun * sunShare(query, surface.rayOrigin(frame.lightDirection), frame.lightDirection,
                    Medium::Air);
            }
            light = lerp(unseen, light, seen.a);
        }
        light += nightVisionLift(surface.skyLight) * sourcelessShare(surface.normal);
        radiance *= shareBesideGlow(emission, radiance) * light;
    }

    return linearToGamma(radiance + emission);
}

// The water that a camera ray is in behind the first surface of it, as long as that isn't the camera's own. It goes on
// behind other layers.
struct WaterBody
{
    bool exists = false;
    float start = 0;
    float3 color = 0;

    // How much more of what lies behind the water is hidden at one distance than at another.
    float opacityBetween(float near, float far)
    {
        return 1 - (1 - waterOpacity(far - start)) / (1 - waterOpacity(near - start));
    }
};

// A glass frame can fill a pixel while its clear middle mostly shows the scenery behind it.
struct PictureLayer
{
    float share = 0;
    uint index = 0;
    float3 position = 0;
    float depth = 0;

    [mutating]
    void consider(uint layer, float3 point, float visibleShare, float3 behindMirror = 0)
    {
        if (visibleShare > share)
        {
            share = visibleShare;
            index = layer;
            // The edge is on the pane or water even when the picture in it lies behind the mirror.
            depth = viewDepth(point);
            position = point + behindMirror;
        }
    }

    float4 motion(SceneHit hit)
    {
        float3 previous = loadPrevPosition(geometryRecords[hit.record], hit.triangle, hit.barycentrics,
            position, frame.cameraDelta);
        float2 uv = clipUv(mul(frame.worldToClip, float4(position, 1)));
        float2 prevUv = clipUv(mul(frame.prevWorldToClip, float4(previous, 1)));
        return float4(prevUv - uv, depth, hit.hasFlag(FLAG_DYNAMIC) ? MOTION_DYNAMIC : 0);
    }
};

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float4 opaque = motionVectorImage[pixel];
    // The sky is farther away than a half can hold. It must still win TAA's nearest-depth test against empty space.
    float4 motion = float4(opaque.xy, max(viewZImage[pixel], -65504), opaque.w);

    float4 firstLayer = translucentAddOutput[pixel];
    if (firstLayer.a == 0)
    {
        pictureMotionOutput[pixel] = motion;
        translucentMulOutput[pixel] = 1;
        return;
    }

    RayQuery<RAY_FLAG_NONE> query;
    ViewPath path = viewPathOf(pixel);
    RayFootprint footprint = cameraFootprint(pixel);
    LayerStack layers = layersAlong(query, path, footprint, firstLayer);

    AirLayer result = AirLayer();
    WaterBody waterBody = {};
    PictureLayer picture = {};
    TracedLayerLight layerLight = {};
    for (uint i = 0; i < layers.count && result.transmittance.x > MIN_TRANSMITTANCE; i++)
    {
        SceneHit hit = layers.hits[i];
        float3 direction = path.directionAt(hit.distance);
        Surface surface = layerSurface(hit, direction, firstLayer);
        AirLayer fog = fogAlong(path.direction, hit.distance);
        if (isNetherPortal(hit, surface))
        {
            float4 portal = shadeNetherPortal(query, pixel, hit, surface, direction);
            picture.consider(i, surface.position, result.transmittance.x * portal.a);
            result.append(fog.over(linearToGamma(portal.rgb)), portal.a);
            continue;
        }

        float4 texel = layerTexel(hit, surface, direction, footprint);
        bool hasNext = i + 1 < layers.count;
        float nextDistance = hasNext ? layers.hits[i + 1].distance : path.distance;

        LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance,
            waterBehind(layers, i, path.distance), path.groundHeight);

        float3 color = material.color;
        if (!hit.hasFlag(FLAG_UNLIT) && material.opacity > 0)
        {
            float4 light = layerLight.on(surface, material.normal);
            float sunlitShare = (1 - light.a) * shareFrom(surface, material.normal, frame.lightDirection);
            if (sunlitShare > MIN_RAY_SHARE)
            {
                light.rgb += directRadiance() * sunlitShare * sunRay(query, surface.rayOrigin(frame.lightDirection),
                    frame.lightDirection, Medium::Air, frame.pixelSpread * hit.distance, false).share;
            }
            color *= linearToGamma(lightWithOwn(surface, material.normal, light.rgb));
        }

        float share = result.transmittance.x * material.shownShare();
        float3 behindMirror = 0;
        if (material.reflectance > 0)
        {
            float3 reflected = reflect(direction, material.normal);
            reflected = normalize(reflected - 2 * min(dot(reflected, surface.geometricNormal), 0)
                * surface.geometricNormal);
            SceneHit mirrored = SceneHit.none();
            RayFootprint reflectedFootprint = RayFootprint.cone(reflected, frame.textureSpread);
            AirLayer reflectedLayers = AirLayer();
            bool tracesReflection = frame.has(Feature::SpecularReflections)
                && result.transmittance.x * material.reflectance > MIN_RAY_SHARE;
            if (tracesReflection)
            {
                mirrored = traceReflection(query, surface.rayOrigin(reflected), reflected,
                    reflectedFootprint, 1, layerLight, reflectedLayers);
            }

            float3 reflection;
            if (mirrored.exists())
            {
                float reflectedDistance = mirrored.distance;
                mirrored.distance += hit.distance;
                Mirror mirror = { surface.position, surface.geometricNormal };
                reflection = reflectedLayers.over(reflectedSurface(query, mirrored, reflected,
                    reflectedFootprint, mirror));

                // Unfold the reflected ray through the local tangent plane. A pillar across a pool moves much
                // less in a strafe than the patch of water in front of it. Keep foam and faint glints on the water.
                float reflectedLight = luma(reflection) * material.reflectance;
                float bodyLight = luma(color) * material.opacity * (1 - material.reflectance);
                // Blend near an even split so a ripple cannot switch between two speeds in one step.
                float fraction = reflectedLight / max(reflectedLight + bodyLight, 1e-5);
                behindMirror = direction * reflectedDistance * smoothstep(0.4, 0.6, fraction);
            }
            else
            {
                // Without a ray, the sky is in the mirror as far as it lights the surface.
                float noise = spatiotemporalNoise(pixel, frame.frameIndex).x;
                float spread = mirrorSpread(surface, direction, hit.distance);
                reflection = skyInMirror(surface.position, reflected, 1, spread, noise);
                if (isWater(surface.translucentBlock))
                {
                    // Ripples also mirror the sun beside this part of the sky, so it is taken to be in view as well.
                    float3 sun = directRadiance() * cloudShadow(surface.position)
                        * glitter(surface, material.normal, direction, hit.distance);
                    reflection = linearToGamma(gammaToLinear(reflection) + sun);
                }
                bool isShaded = !tracesReflection && frame.dimension != Dimension::Nether;
                reflection = reflectedLayers.over(reflection * (isShaded ? surface.skyLight : 1));
            }
            result.append(fog.over(reflection), material.reflectance);
        }

        // What only adds light leaves everything behind it as it is.
        if (hit.hasFlag(FLAG_ADDITIVE))
        {
            result.light += share * color * fog.transmittance;
            continue;
        }

        picture.consider(i, surface.position, share, behindMirror);
        float3 bodyColor = fog.over(color);
        result.append(bodyColor, material.opacity);
        if (isWater(surface.translucentBlock))
        {
            bool exists = surface.translucentBlock == TranslucentBlock::Water && frame.cameraMedium != Medium::Water;
            waterBody = { exists, hit.distance, bodyColor };
        }
        else if (waterBody.exists)
        {
            result.append(waterBody.color, waterBody.opacityBetween(hit.distance, nextDistance));
        }
    }

    if (picture.share > result.transmittance.x)
        motion = picture.motion(layers.hits[picture.index]);
    pictureMotionOutput[pixel] = motion;
    translucentAddOutput[pixel] = float4(result.light, layers.count > 0 ? max(layers.hits[0].distance, 1e-3) : 0);
    translucentMulOutput[pixel] = result.transmittance.x;
}
