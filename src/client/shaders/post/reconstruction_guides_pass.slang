// Tells DLSS Ray Reconstruction what lies behind the noise of each pixel: how the surface there reflects light, where it
// faces, and how what it mirrors moves. NVIDIA's DLSS-RR Integration Guide says what it expects. Traces nothing.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import material.brdf;

[[vk::binding(5, 1)]] Texture2D<float2> materialImage;
// As the rays have left it. Only valid with Feature.SpecularReflections or Feature.EmissiveLights.
[[vk::binding(6, 1)]] Texture2D<float4> specularImage;
[[vk::binding(7, 1)]] Texture2D<float> translucentMulImage;
[[vk::binding(8, 1)]] Texture2D<float4> pictureMotionImage;
[[vk::binding(9, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> diffuseAlbedoOutput;
[[vk::binding(10, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> specularAlbedoOutput;
[[vk::binding(11, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalRoughnessOutput;
[[vk::binding(12, 1)]] [[vk::image_format("rg16f")]] RWTexture2D<float2> specularMotionOutput;
// Only valid with DebugView.ReconstructionGuides.
[[vk::binding(13, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> debugOutput;

// What the guide has for the sky. It leaves the color as the only thing to go by.
static const float3 UNKNOWN_ALBEDO = 0.5;
static const float DEBUG_MOTION_SCALE = 40;

struct Guides
{
    // Both linear.
    float3 diffuseAlbedo;
    float3 specularAlbedo;
    float3 normal;
    float roughness;
    // As in Target.PICTURE_MOTION.
    float2 specularMotion;
};

// How far the middle of what a rough surface mirrors is from the surface's normal, on the way to where a flat mirror
// would show it. "Moving Frostbite to Physically Based Rendering", Lagarde and de Rousiers.
float mirrorLikeness(float roughness)
{
    float smoothness = 1 - roughness;
    return smoothness * (sqrt(smoothness) + roughness);
}

float2 staticMotion(float3 position)
{
    float2 prevUv = clipUv(mul(frame.prevWorldToClip, float4(position + frame.cameraDelta, 1)));
    return prevUv - clipUv(mul(frame.worldToClip, float4(position, 1)));
}

// What a flat mirror shows stays where it is in the world, as far behind the mirror as the real thing is before it.
// Whatever else moves the surface moves that along.
float2 mirroredMotion(VisibleSurface surface, float2 surfaceMotion, float hitDistance)
{
    float3 image = surface.position - surface.view * hitDistance * mirrorLikeness(surface.roughness);
    return surfaceMotion + staticMotion(image) - staticMotion(surface.position);
}

Guides guidesAt(uint2 pixel)
{
    float4 albedo = albedoImage[pixel];
    float2 motion = pictureMotionImage[pixel].xy;
    if (isSky(albedo.a))
        return { UNKNOWN_ALBEDO, 0, 0, 0, motion };

    VisibleSurface surface = loadVisibleSurface(pixel);
    Guides guides;
    guides.diffuseAlbedo = srgbToLinear(albedo.rgb);
    guides.specularAlbedo = 0;
    guides.normal = surface.isLitFlat() ? loadReliefNormal(pixel, surface) : normalRoughnessImage[pixel].xyz;
    guides.roughness = surface.roughness;
    guides.specularMotion = motion;
    if (isLit(albedo.a))
    {
        float2 material = materialImage[pixel];
        Gloss gloss = { material.x, material.y };
        guides.specularAlbedo = specularReflectance(gloss.straightOn(guides.diffuseAlbedo),
            saturate(dot(surface.normal, surface.view)), surface.roughness);
        guides.diffuseAlbedo *= (1 - gloss.metalness) * (1 - guides.specularAlbedo);

        float2 surfaceMotion = motionVectorImage[pixel].xy;
        bool isBehindLayer = any(motion != surfaceMotion);
        if (!isBehindLayer && surface.roughness < MAX_TRACED_ROUGHNESS
            && frame.has(Feature::SpecularReflections | Feature::EmissiveLights))
            guides.specularMotion = mirroredMotion(surface, surfaceMotion, specularImage[pixel].a);
    }

    // Water and glass have light of their own, which is smooth. The transmission is that of gamma-encoded light.
    float behindLayers = pow2(translucentMulImage[pixel]);
    guides.diffuseAlbedo = lerp(UNKNOWN_ALBEDO, guides.diffuseAlbedo, behindLayers);
    guides.specularAlbedo *= behindLayers;
    guides.roughness *= behindLayers;
    return guides;
}

// All of them at once: both albedos above, and the normals and the motion below.
float3 debugColor(uint2 pixel)
{
    uint2 middle = frame.size / 2;
    Guides guides = guidesAt(pixel * 2 % frame.size);
    if (pixel.y >= middle.y)
        return linearToSrgb(pixel.x < middle.x ? guides.diffuseAlbedo : guides.specularAlbedo);
    return pixel.x < middle.x
        ? guides.normal * 0.5 + 0.5 : float3(abs(guides.specularMotion) * DEBUG_MOTION_SCALE, guides.roughness);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    Guides guides = guidesAt(pixel);
    diffuseAlbedoOutput[pixel] = guides.diffuseAlbedo;
    specularAlbedoOutput[pixel] = guides.specularAlbedo;
    normalRoughnessOutput[pixel] = float4(guides.normal, guides.roughness);
    specularMotionOutput[pixel] = guides.specularMotion;
    if (frame.debugView == DebugView::ReconstructionGuides)
        debugOutput[pixel] = float4(debugColor(pixel), 1);
}
