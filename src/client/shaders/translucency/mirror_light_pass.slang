// Finds the light on what the layers of layer_light_pass.slang mirror, as if they had no waves. FrameDenoisers makes it
// smooth, and translucency_pass.slang looks it up for what the camera doesn't see anywhere else in the picture. That
// pass also adds the sun, whose shadows are sharp there.
import common.color;
import common.frame;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.indirect.light_path;
import translucency.layer_light;

// Target.LAYER_NORMAL and Target.LAYER_DEPTH
[[vk::binding(0, 1)]] Texture2D<float4> layerNormalImage;
[[vk::binding(1, 1)]] Texture2D<float> layerDepthImage;
// Target.MIRROR_LIGHT and the images that say what it lies on: surfaces where they seem to be, behind the mirror.
[[vk::binding(2, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> lightOutput;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> normalOutput;
[[vk::binding(4, 1)]] [[vk::image_format("r32f")]] RWTexture2D<float> depthOutput;
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> motionOutput;

static const uint RANDOM_STREAM = 1;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    uint2 pixel = pixelOfLight(texel);
    if (any(pixel >= frame.size))
        return;

    lightOutput[texel] = 0;
    normalOutput[texel] = 0;
    depthOutput[texel] = SKY_VIEW_Z;
    motionOutput[texel] = 0;
    float layerDepth = layerDepthImage[texel];
    float4 layerNormal = layerNormalImage[texel];
    if (layerDepth == SKY_VIEW_Z || layerNormal.w == NO_MIRROR)
        return;

    float3 direction = cameraRay(pixel);
    Mirror mirror = { reconstructPosition(direction, layerDepth), layerNormal.xyz };
    float3 reflected = reflect(direction, mirror.normal);
    RayFootprint footprint = RayFootprint.cone(reflected, frame.textureSpread);
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit = trace(query, rayOriginOn(mirror.position, mirror.normal, reflected), reflected,
        MASK_SOLID, footprint);
    if (!hit.exists())
        return;

    PathVertex vertex = PathVertex(hit, reflected, footprint, 0);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float2 noise = spatiotemporalNoise(texel + INDIRECT_NOISE_OFFSET, frame.frameIndex);
    Bounce light = vertex.lightBesideSun(query, noise, random);

    float3 previous = loadPrevPosition(geometryRecords[hit.record], hit.triangle, hit.barycentrics,
        vertex.position, frame.cameraDelta);
    Mirror previousMirror = { mirror.position + frame.cameraDelta, mirror.normal };
    float3 image = mirror.imageOf(vertex.position);
    lightOutput[texel] = float4(denoisableLight(light.radiance), light.distance);
    normalOutput[texel] = float4(reflect(vertex.surface.geometricNormal, mirror.normal), MIRROR);
    depthOutput[texel] = viewDepth(image);
    motionOutput[texel] = motionBetween(image, previousMirror.imageOf(previous));
}
