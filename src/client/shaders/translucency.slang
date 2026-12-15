// Finds all water, glass, particles and the like in front of each surface of the G-buffer, lights them, traces what they
// reflect, and lays them over each other. composite.slang then puts the result over the surface.
//
// They are mixed gamma-encoded, as Complementary Shaders does.
import atmosphere;
import celestial;
import clouds;
import color;
import entity_effects;
import fog;
import frame;
import hit_material;
import ipbr;
import lighting;
import lights;
import night_sky;
import noise;
import portals;
import sky;
import surface;
import terrain;
import tracing;
import translucent_rays;
import water_glass;

[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> translucentAddOutput;
[[vk::binding(6, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> translucentMulOutput;

// Surfaces behind the first few get a reflection of the sky alone.
static const uint MAX_REFLECTION_RAYS = 3;
// Less than this of a pixel isn't worth a ray.
static const float MIN_RAY_SHARE = 0.02;
static const float MIN_TRANSMITTANCE = 0.01;
static const float HIT_BIAS = 1e-3;
// Keeps the ray behind a water surface from finding the same surface again.
static const float TURN_BIAS = 1e-3;
// Below the ground there is no foam.
static const float NO_GROUND = -1e6;

// The way from the camera to the opaque surface, which waves may bend once.
struct ViewPath
{
    float3 direction;
    // From `turnDistance` on.
    float3 bentDirection;
    // 0 for a straight path.
    float turnDistance;
    // MAX_DISTANCE in the sky.
    float distance;
    // Relative to the camera.
    float groundHeight;

    float3 directionAt(float position)
    {
        return turnDistance > 0 && position > turnDistance + TURN_BIAS * 0.5 ? bentDirection : direction;
    }
};

ViewPath viewPathOf(uint2 pixel)
{
    bool sky = isSky(albedoImage[pixel].a);
    float4 refraction = refractionImage[pixel];
    float3 position = loadVisibleSurface(pixel).position;

    ViewPath path;
    path.direction = cameraRay(pixel);
    path.turnDistance = refraction.a;
    path.groundHeight = sky ? NO_GROUND : position.y;
    float3 rest = position - (frame.eye + path.direction * refraction.a);
    path.bentDirection = normalize(sky ? path.direction + refraction.xyz : rest);
    path.distance = sky ? MAX_DISTANCE : refraction.a + length(rest);
    return path;
}

LayerStack layersAlong(inout RayQuery<RAY_FLAG_NONE> query, ViewPath path)
{
    LayerStack layers;
    layers.count = 0;
    if (path.turnDistance <= 0)
    {
        traceLayers(query, frame.eye, path.direction, 0, path.distance, 0, layers);
        return layers;
    }

    traceLayers(query, frame.eye, path.direction, 0, path.turnDistance + TURN_BIAS * 0.5, 0, layers);
    traceLayers(query, frame.eye + path.direction * path.turnDistance, path.bentDirection, TURN_BIAS,
        path.distance - path.turnDistance, path.turnDistance, layers);
    return layers;
}

// All light on a surface, linear, where `sun` is the share of the sun's. Vanilla's light levels stand in for the rest,
// as few rays of their own would be too noisy on something so clear.
float3 lightOn(float3 normal, float3 sun, float cosLight, float skyLight, float blockLight)
{
    return directRadiance() * cosLight * sun + ambientIllumination(normal, skyLight) + blockIllumination(blockLight)
        + minLight(skyLight);
}

// What a reflection shows of a surface, gamma-encoded.
float3 reflectedSurface(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float travelled)
{
    Surface surface = hit.surface(direction);
    IpbrMaterial material = materialOf(hit, surface, direction, (travelled + hit.distance) * frame.pixelSpread);
    material.evaluate();
    material.color = withEntityEffects(surface, material.color);
    float3 albedo = material.color;
    float3 radiance = srgbToLinear(albedo);
    if (!hit.hasFlag(FLAG_UNLIT))
    {
        float cosLight = directCosine(surface.normal);
        float3 origin = surface.position + surface.geometricNormal * HIT_BIAS;
        float3 sun = cosLight > 0 ? sunShare(query, origin, surface.skyLight) * cloudShadow(origin) : 0;
        radiance *= lightOn(surface.normal, sun, cosLight, surface.skyLight, surface.blockLight);
        float glow = hit.hasFlag(FLAG_DYNAMIC)
            ? selfLitGlow(surface)
            : blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
        radiance += emittedRadiance(material, glow);
    }

    float3 offset = surface.position - frame.eye;
    Fog fog = fogAlong(normalize(offset), length(offset));
    return linearToGamma(radiance) * fog.transmittance + fog.light;
}

// What a reflection shows of the sky, gamma-encoded. Where little of it reaches, the layer's own `color` takes its place.
float3 reflectedSkyOn(Surface surface, LayerMaterial material, float3 color, float3 sun, float3 view, float3 direction,
                      float noise)
{
    float openness = saturate(max(surface.skyLight, dot(sun, sun) / 3));
    switch (frame.dimension)
    {
    case DIM_NETHER:
        return frame.netherColor;
    case DIM_END:
        return (END_SKY + endStars(direction)) * openness;
    default:
        float3 sky = skyGamma(direction, frame.cameraMedium != MEDIUM_WATER)
            + nightStars(direction) + nightGlow(direction, noise, AURORA_STEPS_REFLECTED);
        if (frame.clouds != 0)
            sky = linearToGamma(evaluateCloudsForReflection(gammaToLinear(sky), surface.position, direction, noise));
        if (any(sun > 0))
        {
            float highlight = layerHighlight(material, surface.geometricNormal, view) * highlightStrength();
            sky += highlight * highlightColor() * sun * (1 - frame.rainFactor);
        }
        return lerp(color * 0.5, sky, openness);
    }
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    RayQuery<RAY_FLAG_NONE> query;
    ViewPath path = viewPathOf(pixel);
    LayerStack layers = layersAlong(query, path);

    float3 light = 0;
    float3 airTint = 1;
    float transmittance = 1;
    uint reflectionRays = 0;
    // The water that the path is in behind the first surface of it, as long as that isn't the camera's own.
    bool inWater = false;
    float waterStart = 0;
    float3 waterColor = 0;

    for (uint i = 0; i < layers.count && transmittance > MIN_TRANSMITTANCE; i++)
    {
        SceneHit hit = layers.hits[i];
        float3 direction = path.directionAt(hit.distance);
        Surface surface = hit.surface(direction);
        Fog fog = fogAlong(path.direction, hit.distance);
        // --- Milestone #9 ---
        if (isNetherPortal(hit, surface))
        {
            float4 portal = shadeNetherPortal(query, pixel, hit, surface, direction);
            if (portal.a > 0)
            {
                float share = transmittance * portal.a;
                light += share * (linearToGamma(portal.rgb) * fog.transmittance + fog.light);
                transmittance *= 1 - portal.a;
            }
            continue;
        }
        // --- End of Milestone #9 ---
        float4 texel = sampleSurface(hit, surface, hit.distance * frame.pixelSpread);
        texel.rgb = withEntityEffects(surface, texel.rgb);
        // Blurred by the distance, the frame of clear glass would spread over all of it.
        if (surface.material == MATERIAL_GLASS)
            texel.a = min(texel.a, sampleSurface(hit, surface, 0).a);
        bool hasNext = i + 1 < layers.count;
        float nextDistance = hasNext ? layers.hits[i + 1].distance : path.distance;

        // Water hides what is behind it as if it reached all the way to the ground. Only something in the water splits
        // that in two, so that it isn't hidden by the water behind it.
        bool water = isWater(surface.material);
        float depth = path.distance - hit.distance;
        if (surface.material == MATERIAL_WATER && hasNext && !isWater(layers.hits[i + 1].material()))
            depth = nextDistance - hit.distance;
        LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance, depth, path.groundHeight);

        bool isPlain = surface.material == MATERIAL_NONE;
        float share = transmittance * material.opacity;
        float3 origin = surface.position + surface.geometricNormal
            * (dot(surface.geometricNormal, frame.lightDirection) >= 0 ? HIT_BIAS : -HIT_BIAS);
        // Without a ray, particles are in the sun wherever the sky reaches.
        float3 sun = isPlain || share < MIN_RAY_SHARE ? surface.skyLight : sunTint(query, origin, surface.skyLight);

        float3 color = material.color;
        if (!hit.hasFlag(FLAG_UNLIT))
        {
            float3 normal = material.isEvenlyLit ? float3(0, 1, 0) : material.normal;
            float cosLight = material.isEvenlyLit ? 1 : directCosine(normal);
            float3 sunlight = isPlain ? sun : celestialShare(sun);
            color *= linearToGamma(lightOn(normal, sunlight, cosLight, surface.skyLight, surface.blockLight));
        }
        float3 bodyColor = color * fog.transmittance + fog.light;

        if (material.reflectance > 0)
        {
            float3 reflected = reflect(direction, material.normal);
            reflected = normalize(reflected - 2 * min(dot(reflected, surface.geometricNormal), 0)
                * surface.geometricNormal);
            SceneHit mirrored = {};
            mirrored.distance = MAX_DISTANCE;
            if (frame.specularReflections != 0 && reflectionRays < MAX_REFLECTION_RAYS
                && share * material.reflectance > MIN_RAY_SHARE)
            {
                SceneHit unused;
                trace(query, surface.position + surface.geometricNormal * HIT_BIAS, reflected, RAY_FLAG_NONE,
                    MASK_OPAQUE | MASK_SHADOW_ONLY, frame.pixelSpread, mirrored, unused);
                reflectionRays++;
            }

            float skyNoise = spatiotemporalNoise(pixel, frame.frameIndex).x;
            float3 reflection = mirrored.distance < MAX_DISTANCE
                ? reflectedSurface(query, mirrored, reflected, hit.distance)
                : reflectedSkyOn(surface, material, color, sun, direction, reflected, skyNoise);
            color = lerp(color, reflection, material.reflectance);
        }

        // What only adds light leaves everything behind it as it is.
        if (hit.hasFlag(FLAG_ADDITIVE))
        {
            light += share * color * fog.transmittance;
            continue;
        }

        light += share * (color * fog.transmittance + fog.light);
        transmittance *= 1 - material.opacity;
        float fading = squared(squared(min(hit.distance / frame.renderDistanceBlocks, 1)));
        airTint *= lerp(material.airTint, 1, fading);

        if (water)
        {
            inWater = surface.material == MATERIAL_WATER && frame.cameraMedium != MEDIUM_WATER;
            waterStart = hit.distance;
            waterColor = bodyColor;
            continue;
        }
        if (!inWater)
            continue;

        float behind = 1 - (1 - waterOpacity(nextDistance - waterStart)) / (1 - waterOpacity(hit.distance - waterStart));
        light += transmittance * behind * waterColor;
        transmittance *= 1 - behind;
    }

    translucentAddOutput[pixel] = float4(light, layers.count > 0 ? max(layers.hits[0].distance, 1e-3) : 0);
    translucentMulOutput[pixel] = float4(airTint, transmittance);
}
