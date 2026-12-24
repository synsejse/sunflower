// The scene's light as the composite pass left it, or as an upscaler has enlarged it since, with the widened distant
// lights, for the passes that start from it. Pixels are those of the finished picture.
module post_scene;
import common.color;
import common.frame;
import post.bloom.distant_light_bokeh;

[[vk::binding(1, 1)]] Texture2D<float4> sceneImage;
// These four have the size that the frame was traced at.
[[vk::binding(2, 1)]] Texture2D<float> viewZImage;
[[vk::binding(3, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(4, 1)]] Texture2D<float> translucentMulImage;
// Without what an upscaler or anti-aliasing has made of the edges.
[[vk::binding(5, 1)]] Texture2D<float4> tracedSceneImage;

static const int2 CROSS[4] = { int2(0, 1), int2(0, -1), int2(1, 0), int2(-1, 0) };
// How much farther away one neighbour has to be than another for an edge between them.
static const float EDGE_STEP = 1.05;

// How far away the things are that a pixel shows.
public struct SceneDistances
{
    // To the nearest water, glass or the like, if there is any.
    public float layer = 0;
    public float surface = 0;
    // How much of the surface shows through all such layers.
    public float surfaceShare = 0;

    __init(uint2 traced)
    {
        layer = translucentAddImage[traced].a;
        surface = rayDistance(cameraRay(traced), viewZImage[traced]);
        surfaceShare = translucentMulImage[traced];
    }

    float mean()
    {
        return lerp(layer, surface, surfaceShare);
    }
};

// The traced pixels on one side of an edge.
struct EdgeSide
{
    SceneDistances distances;
    float3 color;
    float count;

    [mutating]
    void add(SceneDistances distances, float3 color)
    {
        this.distances.layer += distances.layer;
        this.distances.surface += distances.surface;
        this.distances.surfaceShare += distances.surfaceShare;
        this.color += color;
        count++;
    }

    [mutating]
    void average()
    {
        distances.layer /= count;
        distances.surface /= count;
        distances.surfaceShare /= count;
        color /= count;
    }
};

// The distances around a pixel of the picture. Each is only known for a single point that moves with the jitter, while
// the edges in the picture are smooth and still. So a pixel's color has to tell how much of it is on which side.
public struct EdgeDistances
{
    public SceneDistances near;
    public SceneDistances far;
    public float farShare = 0;

    // `light` is what the picture shows at `uv`.
    public __init(float2 uv, float3 light)
    {
        int2 middle = int2(floor((uv - frame.jitter) * frame.size));
        SceneDistances distances[9];
        float nearest = 1e30;
        float farthest = 0;
        for (int i = 0; i < 9; i++)
        {
            distances[i] = SceneDistances(neighbour(middle, i));
            nearest = min(nearest, distances[i].mean());
            farthest = max(farthest, distances[i].mean());
        }
        near = distances[4];
        far = distances[4];
        if (farthest < nearest * EDGE_STEP)
            return;

        EdgeSide sides[2] = {};
        float border = sqrt(nearest * farthest);
        for (int i = 0; i < 9; i++)
        {
            int side = distances[i].mean() < border ? 0 : 1;
            sides[side].add(distances[i], compressed(tracedSceneImage[neighbour(middle, i)].rgb));
        }
        sides[0].average();
        sides[1].average();
        near = sides[0].distances;
        far = sides[1].distances;
        float3 across = sides[1].color - sides[0].color;
        farShare = saturate(dot(compressed(light) - sides[0].color, across) / max(dot(across, across), 1e-6));
    }

    static uint2 neighbour(int2 middle, int index)
    {
        return uint2(clamp(middle + int2(index % 3, index / 3) - 1, 0, int2(frame.size) - 1));
    }

    // Bright light would drown out everything else.
    static float3 compressed(float3 light)
    {
        light *= frame.exposure;
        return light / (1 + luma(light));
    }
};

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
