// Finds all water, glass, particles and the like in front of each surface of the G-buffer, lights them, traces what
// they reflect, and lays them over each other. composite_pass.slang then puts the result over the surface.
//
// Only where the camera ray of the G-buffer pass has come by any, which it leaves in the alpha of translucentAddOutput.
//
// They are mixed gamma-encoded, as Complementary Shaders does.
import air.air_layer;
import air.fog;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.celestial_highlight;
import material.entity_effects;
import material.hit_material;
import material.portals;
import sky.atmosphere;
import sky.celestial;
import sky.clouds;
import sky.night_sky;
import sky.sky;
import translucency.translucent_light;
import translucency.translucent_rays;
import translucency.view_path;
import translucency.water_glass;

[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> translucentAddOutput;
[[vk::binding(6, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> translucentMulOutput;
// Target.PICTURE_MOTION. Lighting and NRD still need the opaque surface's motion and depth.
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> pictureMotionOutput;

// Surfaces behind the first few get a reflection of the sky alone.
static const uint MAX_REFLECTION_RAYS = 3;
// Less than this of a pixel isn't worth a ray.
static const float MIN_RAY_SHARE = 0.02;
static const float MIN_TRANSMITTANCE = 0.01;

// Light on a translucent surface from everything but the sun, and what the radiance cache knows of the sun's.
SmoothLight lightOn(Surface surface, float3 normal)
{
    float3 light = illumination(normal, surface.skyLight, surface.blockLight);
    if (!frame.has(Feature::TranslucentLight) || surface.translucentBlock == TranslucentBlock::None)
        return { light, 0, 0 };

    SmoothLight found = smoothLight(surface.position, lightNormalOf(surface), CellContent::Translucent);
    return { lerp(light, found.light, found.share) + heldLightThrough(surface), found.sun, found.share };
}

// The same for an opaque surface that is seen in a reflection. A few rays would be too noisy on something so clear, so
// the radiance cache has to know it.
float3 lightBesideSunOn(SceneHit hit, Surface surface)
{
    float3 light = illumination(surface.normal, surface.skyLight, surface.blockLight);
    if (!frame.has(Feature::TranslucentLight) || hit.hasFlag(FLAG_DYNAMIC))
        return light;

    bool isPlanted = isPlant(surface.foliage);
    SmoothLight found = smoothLight(surface.position, isPlanted ? float3(0, 1, 0) : surface.geometricNormal,
        surface.foliage != Foliage::None ? CellContent::Foliage : CellContent::Solid);
    return lerp(light, found.light, found.share);
}

// What a reflection shows of a surface, gamma-encoded.
float3 reflectedSurface(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction)
{
    ShadedHit shaded = ShadedHit(hit, direction, RayFootprint.cone(frame.pixelSpread));
    Surface surface = shaded.surface;
    float3 radiance = srgbToLinear(shaded.material.color);
    if (!hit.hasFlag(FLAG_UNLIT))
    {
        float distance = length(surface.position);
        float3 sun = sunlightOn(surface.foliage, surface.normal, distance);
        float3 visibility = any(sun > 0) ? sunShareOn(query, hit, surface) * cloudShadow(surface.position) : 0;
        float3 emission = shaded.emission();
        float3 light = sun * visibility + lightBesideSunOn(hit, surface);
        radiance = radiance * shareBesideGlow(emission, radiance) * light + emission;
        radiance = addTransmittedLight(radiance, surface.foliage, -direction, distance, visibility);
    }

    float3 offset = surface.position - frame.eye;
    return fogAlong(normalize(offset), length(offset)).over(linearToGamma(radiance));
}

// What a reflection shows of the sky, gamma-encoded. Where little of it reaches, the layer's own `color` takes its
// place.
float3 reflectedSkyOn(Surface surface, LayerMaterial material, float3 color, float3 sun, float3 view, float3 direction,
                      float noise)
{
    float openness = saturate(max(surface.skyLight, dot(sun, sun) / 3));
    switch (frame.dimension)
    {
    case Dimension::Nether:
        return frame.netherColor;
    case Dimension::End:
        return (END_SKY + endStars(direction)) * openness;
    default:
        float3 aurora = auroraBorealis(direction, noise, AURORA_STEPS_REFLECTED);
        float3 sky = skyGamma(direction, frame.cameraMedium != Medium::Water) + nightStars(direction) + aurora
            + nightNebula(direction);
        if (frame.has(Feature::Clouds))
            sky = reflectedClouds(surface.position, direction, noise, aurora).air.over(sky);
        if (any(sun > 0))
        {
            float3 highlight = celestialHighlight(
                material.normal, surface.geometricNormal, -view, material.smoothness);
            sky += highlight * material.highlight * sun * (1 - frame.rainFactor);
        }
        return lerp(color * 0.5, sky, openness);
    }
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
            position, frame.cameraDelta, frame.prevWind);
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
    LayerStack layers = layersAlong(query, path, firstLayer);

    AirLayer result = AirLayer();
    float3 airTint = 1;
    uint reflectionRays = 0;
    WaterBody waterBody = {};
    PictureLayer picture = {};
    for (uint i = 0; i < layers.count && result.transmittance.x > MIN_TRANSMITTANCE; i++)
    {
        SceneHit hit = layers.hits[i];
        float3 direction = path.directionAt(hit.distance);
        Surface surface = hit.surface(direction);
        // Keep wave phase and the cell for lighting independent of the rounding of the cached weights.
        if (firstLayer.a < 0)
            surface.position = frame.eye + direction * hit.distance;
        AirLayer fog = fogAlong(path.direction, hit.distance);
        if (isNetherPortal(hit, surface))
        {
            float4 portal = shadeNetherPortal(query, pixel, hit, surface, direction);
            picture.consider(i, surface.position, result.transmittance.x * portal.a);
            result.append(fog.over(linearToGamma(portal.rgb)), portal.a);
            continue;
        }

        float4 texel = sampleSurface(hit, surface, hit.distance * frame.pixelSpread);
        texel.rgb = withEntityEffects(surface, texel.rgb);
        // Blurred by the distance, the frame of clear glass would spread over all of it.
        if (surface.translucentBlock == TranslucentBlock::Glass)
            texel.a = min(texel.a, sampleSurface(hit, surface, 0).a);
        bool hasNext = i + 1 < layers.count;
        float nextDistance = hasNext ? layers.hits[i + 1].distance : path.distance;

        // Water hides what is behind it as if it reached all the way to the ground. Only something in the water splits
        // that in two, so that it isn't hidden by the water behind it.
        bool entersWater = surface.translucentBlock == TranslucentBlock::Water;
        float depth = path.distance - hit.distance;
        if (entersWater && hasNext && !isWater(layers.hits[i + 1].translucentBlock()))
            depth = nextDistance - hit.distance;
        LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance, depth, path.groundHeight);

        bool isPlain = surface.translucentBlock == TranslucentBlock::None;
        float share = result.transmittance.x * material.opacity;
        float3 normal = material.isEvenlyLit ? float3(0, 1, 0) : material.normal;
        SmoothLight known = lightOn(surface, normal);
        // Without a ray, particles are in the sun wherever the sky reaches.
        bool tracesSun = !isPlain && share >= MIN_RAY_SHARE;
        // Where the radiance cache knows the sun's light in the water, only the glitter of the sun asks whether the
        // surface is in it, and gets its ray then.
        float knownSun = tracesSun && takesSunInDepth(surface) ? known.share : 0;
        bool isSunPending = knownSun >= 1;
        float3 sun = tracesSun && !isSunPending
            ? sunTint(query, surface.rayOrigin(frame.lightDirection), surface.skyLight)
            : surface.skyLight;

        float3 color = material.color;
        if (!hit.hasFlag(FLAG_UNLIT))
        {
            float cosLight = material.isEvenlyLit ? 1 : directCosine(normal);
            float3 sunLight = directRadiance() * (isPlain ? sun : celestialShare(sun));
            color *= linearToGamma(lerp(sunLight, known.sun, knownSun) * cosLight + known.light);
        }
        float3 bodyColor = fog.over(color);
        float3 behindMirror = 0;

        if (material.reflectance > 0)
        {
            float3 reflected = reflect(direction, material.normal);
            reflected = normalize(reflected - 2 * min(dot(reflected, surface.geometricNormal), 0)
                * surface.geometricNormal);
            SceneHit mirrored = SceneHit.none();
            if (frame.has(Feature::SpecularReflections) && reflectionRays < MAX_REFLECTION_RAYS
                && share * material.reflectance > MIN_RAY_SHARE)
            {
                mirrored = trace(query, surface.rayOrigin(reflected), reflected, MASK_OPAQUE | MASK_SHADOW_ONLY,
                    RayFootprint.cone(frame.pixelSpread));
                reflectionRays++;
            }

            float3 reflection;
            if (mirrored.exists())
            {
                float reflectedDistance = mirrored.distance;
                mirrored.distance += hit.distance;
                reflection = reflectedSurface(query, mirrored, reflected);

                // Unfold the reflected ray through the local tangent plane. A pillar across a pool moves much
                // less in a strafe than the patch of water in front of it. Keep foam and faint glints on the water.
                float reflectedLight = luma(reflection) * material.reflectance;
                float bodyLight = luma(color) * (1 - material.reflectance);
                // Blend near an even split so a ripple cannot switch between two speeds in one step.
                float fraction = reflectedLight / max(reflectedLight + bodyLight, 1e-5);
                behindMirror = direction * reflectedDistance * smoothstep(0.4, 0.6, fraction);
            }
            else
            {
                float noise = spatiotemporalNoise(pixel, frame.frameIndex).x;
                if (isSunPending)
                    sun = sunTint(query, surface.rayOrigin(frame.lightDirection), surface.skyLight);
                reflection = reflectedSkyOn(surface, material, color, sun, direction, reflected, noise);
            }
            color = lerp(color, reflection, material.reflectance);
        }

        // What only adds light leaves everything behind it as it is.
        if (hit.hasFlag(FLAG_ADDITIVE))
        {
            result.light += share * color * fog.transmittance;
            continue;
        }

        picture.consider(i, surface.position, share, behindMirror);
        result.append(fog.over(color), material.opacity);
        float fading = pow4(min(hit.distance / frame.renderDistanceBlocks, 1));
        airTint *= lerp(material.airTint, 1, fading);

        if (isWater(surface.translucentBlock))
        {
            bool exists = entersWater && frame.cameraMedium != Medium::Water;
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
    translucentMulOutput[pixel] = float4(airTint, result.transmittance.x);
}
