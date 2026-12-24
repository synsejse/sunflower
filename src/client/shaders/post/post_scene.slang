// The scene's light as the composite pass left it, or as an upscaler has enlarged it since, with the widened distant
// lights, for the passes that start from it. Pixels are those of the finished picture.
module post_scene;
import common.color;
import common.frame;
import post.bloom.distant_light_bokeh;

[[vk::binding(1, 1)]] Texture2D<float4> sceneImage;
// These three have the size that the frame was traced at.
[[vk::binding(2, 1)]] Texture2D<float> viewZImage;
[[vk::binding(3, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(4, 1)]] Texture2D<float> translucentMulImage;

static const int2 CROSS[4] = { int2(0, 1), int2(0, -1), int2(1, 0), int2(-1, 0) };

// How far away the things are that a pixel shows.
public struct SceneDistances
{
    // To the nearest water, glass or the like, if there is any.
    public float layer;
    public float surface;
    // How much of the surface shows through all such layers.
    public float surfaceShare;
};

public SceneDistances sceneDistances(uint2 pixel)
{
    uint2 traced = tracedPixel(pixel);
    return { translucentAddImage[traced].a, rayDistance(cameraRay(traced), viewZImage[traced]),
        translucentMulImage[traced] };
}

// Linear. Complementary Shaders widens distant lights before it adds the fog. Neighbours have about the same fog, which
// is mixed in the same encoding, so it makes no difference to do so here.
public float3 sceneColor(uint2 pixel)
{
    float3 light = sceneImage[pixel].rgb;
    uint2 traced = tracedPixel(pixel);
    float viewZ = viewZImage[traced];
    if (viewZ <= SKY_VIEW_Z)
        return light;

    float share = distantLightShare(rayDistance(cameraRay(traced), viewZ));
    if (share <= 0)
        return light;

    float3 color = linearToGamma(light);
    float3 sum = color;
    for (int i = 0; i < 4; i++)
    {
        int2 neighbour = clamp(int2(pixel) + CROSS[i], 0, int2(frame.pictureSize) - 1);
        sum += linearToGamma(sceneImage[neighbour].rgb);
    }
    return gammaToLinear(lerp(color, max(color, sum / 5), share));
}
