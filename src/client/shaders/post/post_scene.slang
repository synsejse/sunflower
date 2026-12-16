// The scene's light as the composite pass left it, with the widened distant lights, for the passes that start from it.
module post_scene;
import common.color;
import common.frame;
import post.bloom.distant_light_bokeh;

[[vk::binding(1, 1)]] Texture2D<float4> sceneImage;
[[vk::binding(2, 1)]] Texture2D<float> viewZImage;
[[vk::binding(3, 1)]] Texture2D<float4> translucentAddImage;

static const int2 CROSS[4] = { int2(0, 1), int2(0, -1), int2(1, 0), int2(-1, 0) };

// To the nearest surface, water and glass included.
public float sceneDistance(uint2 pixel)
{
    float translucentDistance = translucentAddImage[pixel].a;
    return translucentDistance > 0 ? translucentDistance : rayDistance(cameraRay(pixel), viewZImage[pixel]);
}

// Linear. Complementary Shaders widens distant lights before it adds the fog. Neighbours have about the same fog, which
// is mixed in the same encoding, so it makes no difference to do so here.
public float3 sceneColor(uint2 pixel)
{
    float3 light = sceneImage[pixel].rgb;
    float viewZ = viewZImage[pixel];
    if (viewZ <= SKY_VIEW_Z)
        return light;

    float share = distantLightShare(rayDistance(cameraRay(pixel), viewZ));
    if (share <= 0)
        return light;

    float3 color = linearToGamma(light);
    float3 sum = color;
    for (int i = 0; i < 4; i++)
    {
        int2 neighbour = clamp(int2(pixel) + CROSS[i], 0, int2(frame.size) - 1);
        sum += linearToGamma(sceneImage[neighbour].rgb);
    }
    return gammaToLinear(lerp(color, max(color, sum / 5), share));
}
