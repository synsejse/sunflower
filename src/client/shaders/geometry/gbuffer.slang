// Traces the camera ray and writes what it hits into the G-buffer. FrameTargets describes each image.
module gbuffer;
import common.color;
import common.frame;
import common.refraction;
import common.visible_surface;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.surface_lighting;
import material.brdf;
import material.hit_material;
import material.ipbr.ipbr;
import material.portals;
import material.relief;
import material.surface_material;
import material.wet_puddles;
import post.bloom.distant_light_bokeh;
import translucency.water_glass;

[[vk::binding(0, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> albedoOutput;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalRoughnessOutput;
[[vk::binding(2, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> viewZOutput;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionVectorOutput;
[[vk::binding(4, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> surfaceMetaOutput;
[[vk::binding(5, 1)]] [[vk::image_format("rg32ui")]] RWTexture2D<uint2> refractionOutput;
[[vk::binding(6, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;
[[vk::binding(7, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> emissionOutput;
[[vk::binding(8, 1)]] [[vk::image_format("rg8")]] RWTexture2D<float2> materialOutput;
// Target.TRANSLUCENT_ADD, which translucency_pass.slang fills in where this pass has found something for it.
[[vk::binding(9, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> translucentAddOutput;

// How much farther or nearer than this frame's camera ray has met it a surface may be in the middle of the pixel.
static const float MAX_STEADY_SHIFT = 0.1;

// Waves show a surface in other pixels than its own, and move on by the next frame. The motion is that of the surface.
float2 screenMotion(float4 prevClip, float4 clip, uint2 pixel, float waterDistance)
{
    bool isBent = waterDistance > 0 || frame.cameraMedium == Medium::Water;
    return clipUv(prevClip) - (isBent ? clipUv(clip) : pixelUv(pixel) + frame.jitter);
}

// The reverse-Z depth that a surface has in the middle of a pixel. What vanilla draws on it is compared to that, and
// would flicker with the jitter otherwise.
float steadyDepth(uint2 pixel, Surface surface, float4 clip, float waterDistance)
{
    float depth = clip.z / clip.w;
    if (all(frame.jitter == 0) || waterDistance > 0)
        return depth;

    float3 direction = steadyCameraRay(pixel);
    float3 offset = surface.position - frame.eye;
    float distance = dot(offset, surface.geometricNormal) / dot(direction, surface.geometricNormal);
    // Almost from the side, the middle of the pixel may miss the surface.
    if (!(abs(distance / length(offset) - 1) < MAX_STEADY_SHIFT))
        return depth;

    float4 steadyClip = mul(frame.worldToClip, float4(frame.eye + direction * distance, 1));
    return steadyClip.z / steadyClip.w;
}

// Where a surface is and how it moves, whatever it looks like. `waterDistance` is how far away the water is whose waves
// have turned the camera ray, or 0.
void writeGeometry(uint2 pixel, SceneHit hit, Surface surface, float waterDistance)
{
    float viewZ = viewDepth(surface.position);
    float4 clip = mul(frame.worldToClip, float4(surface.position, 1));
    viewZOutput[pixel] = viewZ;
    depthOutput[pixel] = steadyDepth(pixel, surface, clip, waterDistance);

    float3 prevPosition = loadPrevPosition(geometryRecords[hit.record], hit.triangle, hit.barycentrics,
        surface.position, frame.cameraDelta);
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(prevPosition, 1)), clip, pixel, waterDistance);
    bool isDynamic = hit.hasFlag(FLAG_DYNAMIC) && surface.foliage != Foliage::Particle;
    motionVectorOutput[pixel] = float4(motion, prevViewDepth(prevPosition) - viewZ,
        isDynamic ? MOTION_DYNAMIC : encodeFoliage(surface.foliage));

    if (frame.has(Feature::WaterWaves))
        refractionOutput[pixel] = packRefraction(surface.position - reconstructPosition(cameraRay(pixel), viewZ),
            waterDistance, false);
}

// Both normals are known once the texture and any puddle have turned the shading normal.
void writeNormals(uint2 pixel, Surface surface, float3 normal, float roughness, bool isDynamic)
{
    float3 metaNormal = surface.geometricNormal;
    swapPlantNormals(surface.foliage, normal, metaNormal);
    if (VisibleSurface.isLitFlat(surface.foliage, isDynamic, roughness))
    {
        metaNormal = normal;
        normal = surface.geometricNormal;
    }
    normalRoughnessOutput[pixel] = float4(normal, roughness);
    surfaceMetaOutput[pixel] = float4(packNormal(metaNormal), surface.skyLight, surface.blockLight);
}

// `mayBeWet` is false for a pass that leaves the puddles out.
void writeSurface<let mayBeWet : bool>(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit,
                                       float3 direction, RayFootprint footprint, float waterDistance)
{
    ShadedHit shaded = ShadedHit(hit, hit.viewedSurface(direction), direction, footprint);
    Surface surface = shaded.surface;
    writeGeometry(pixel, hit, surface, waterDistance);

    if (shaded.glow > 0 || shaded.material.emission > 0)
    {
        shaded.material.color = distantLightAlbedo(
            shaded.material.color, surface.position, surface.geometricNormal, hit.distance);
    }
    float3 emission = shaded.emission();
    emissionOutput[pixel] = emission;

    IpbrMaterial material = shaded.material;
    float3 normal = surface.normal;
    if (!hit.hasFlag(FLAG_DYNAMIC))
    {
        addRelief(surface, material, direction, footprint, normal);
        if (mayBeWet)
            addPuddle(query, surface, direction, footprint, material, normal);
    }
    materialOutput[pixel] = float2(material.metalness, material.reflectance);
    // Other blocks have dark texels between those that glow, and the denoiser would mix the light on both.
    bool isLava = material.id == SurfaceMaterial::Lava;
    bool outshinesLamps = isLava && shareBesideGlow(emission, srgbToLinear(material.color)) == 0;
    float kind = hit.hasFlag(FLAG_UNLIT) ? KIND_UNLIT : outshinesLamps ? KIND_GLOWING : KIND_LIT;
    albedoOutput[pixel] = float4(material.color, kind);
    writeNormals(pixel, surface, normal, surface.foliage == Foliage::Plant ? 1 : roughnessOf(material.smoothness),
        hit.hasFlag(FLAG_DYNAMIC));
}

// Portals only give off light. They still count as lit, so that the surfaces in front of them look the same as
// elsewhere.
void writeEndPortal(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, float3 direction,
                    float waterDistance)
{
    Surface surface = hit.surface(direction);
    writeGeometry(pixel, hit, surface, waterDistance);
    emissionOutput[pixel] = shadeEndPortal(query, pixel, hit, surface);
    materialOutput[pixel] = 0;
    albedoOutput[pixel] = float4(0, 0, 0, KIND_LIT);
    writeNormals(pixel, surface, surface.normal, 1, false);
}

void writeSky(uint2 pixel, float3 direction, float waterDistance)
{
    albedoOutput[pixel] = float4(0, 0, 0, KIND_SKY);
    normalRoughnessOutput[pixel] = 0;
    surfaceMetaOutput[pixel] = 0;
    emissionOutput[pixel] = 0;
    materialOutput[pixel] = 0;
    viewZOutput[pixel] = SKY_VIEW_Z;
    depthOutput[pixel] = 0;

    // Infinitely far away, so that only turning the camera moves it.
    float2 motion = screenMotion(mul(frame.prevWorldToClip, float4(direction, 0)),
        mul(frame.worldToClip, float4(direction, 0)), pixel, waterDistance);
    motionVectorOutput[pixel] = float4(motion, 0, 0);

    if (frame.has(Feature::WaterWaves))
        refractionOutput[pixel] = packRefraction(direction, waterDistance, true);
}

// Looking for puddles takes registers that are held for every pixel, wet or not: 120 instead of 96, which leaves room
// for 12 instead of 16 waves at a time. So there is a pass with them and one without, see gbuffer_pass.slang.
public void writeGBuffer<let mayBeWet : bool>(uint2 pixel)
{
    float3 direction = cameraRay(pixel);
    // Leave valid sky depth and motion for temporal passes, but no surface or translucent layer to light.
    if (any(pixel != frame.tracedPixel(pixel)))
    {
        translucentAddOutput[pixel] = 0;
        writeSky(pixel, direction, 0);
        return;
    }
    RayFootprint footprint = cameraFootprint(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit water;
    float translucentDistance;
    bool waterFirst;
    SceneHit hit = traceWithWater(query, frame.eye, direction, footprint, water, translucentDistance, waterFirst);
    // Most pixels have nothing translucent in front, and a ray that looks for it goes all the way for nothing.
    float4 layer = float4(0, 0, 0, translucentDistance);

    // Waves turn the ray, so it has to look again for what is behind them.
    float waterDistance = 0;
    if (frame.has(Feature::WaterWaves) && water.distance < hit.distance)
    {
        waterDistance = max(water.distance, TURN_BIAS);
        float3 origin = frame.eye + direction * waterDistance;
        Surface surface = water.surface(direction);
        float2 rings = ringsOn(surface, waterDistance, mayBeWet);
        direction = refractedDirection(surface, direction, waterDistance, rings);
        bool clearBehind;
        hit = traceBeyondTurn(query, origin, direction, footprint, clearBehind);
        if (waterFirst && clearBehind && water.distance >= TURN_BIAS)
            layer = waterLayer(water, translucentDistance);
        if (hit.exists())
            hit.distance = min(hit.distance + waterDistance, MAX_DISTANCE - 1);
    }

    translucentAddOutput[pixel] = layer;
    if (!hit.exists())
        writeSky(pixel, direction, waterDistance);
    else if (isEndPortal(hit))
        writeEndPortal(query, pixel, hit, direction, waterDistance);
    else
        writeSurface<mayBeWet>(query, pixel, hit, direction, footprint, waterDistance);
}
