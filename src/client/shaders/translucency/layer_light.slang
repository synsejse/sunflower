// Two images of light that the G-buffer has no place for: on the water, glass or smoke that shows most in a pixel, and
// on what that mirrors. They have a texel for every square of pixels.
module layer_light;
import common.frame;

// The divisor of Target.LAYER_LIGHT and Target.MIRROR_LIGHT. A texel belongs to the pixel at its corner, whose ray it
// has.
static const uint DIVISOR = 2;
// Light counts for another place if that is less than this many blocks off its own plane, and faces this much the same
// way.
static const float SAME_PLANE = 0.25;
static const float SAME_NORMAL = 0.9;
// Of the texels around a place that don't touch it, compared to 1 for one right there. They have to do where only they
// show the same surface.
static const float DISTANT_WEIGHT = 0.02;
static const float UNKNOWN_WEIGHT = 1e-3;

// What the normals of the layers have in their alpha: whether the layer mirrors anything, and whether the light on it
// has the sun's in it already, see takesSunInDepth.
public static const float NO_MIRROR = 0;
public static const float MIRROR = 0.5;
public static const float MIRROR_WITH_SUN = 1;

public uint2 pixelOfLight(uint2 texel)
{
    return texel * DIVISOR;
}

// For NRD, laid out as Target.MOTION_VECTORS. Both are relative to the camera of their frame.
public float4 motionBetween(float3 position, float3 previous)
{
    float2 uv = clipUv(mul(frame.worldToClip, float4(position, 1)));
    float2 prevUv = clipUv(mul(frame.prevWorldToClip, float4(previous, 1)));
    return float4(prevUv - uv, prevViewDepth(previous) - viewDepth(position), 0);
}

// The plane of a layer.
public struct Mirror
{
    public float3 position;
    public float3 normal;

    // Where the camera sees the image of a point.
    public float3 imageOf(float3 point)
    {
        return point - 2 * dot(point - position, normal) * normal;
    }
};

// One of the images, with what says which surface each texel lies on.
public struct LightImage
{
    Texture2D<float4> light;
    Texture2D<float4> normals;
    Texture2D<float> depths;

    public __init(Texture2D<float4> light, Texture2D<float4> normals, Texture2D<float> depths)
    {
        this.light = light;
        this.normals = normals;
        this.depths = depths;
    }

    // The light around a place that seems to be at `position`, and in alpha how much of that has the sun's in it. Where
    // the image shows no such surface, that of others up to `nearbyBlocks` away has to do, or else `unknown`.
    public float4 around(float3 position, float3 normal, float4 unknown, float nearbyBlocks = 0)
    {
        float2 uv = clipUv(mul(frame.worldToClip, float4(position, 1))) - frame.jitter;
        float2 place = (uv * frame.size - 0.5) / DIVISOR;
        int2 first = int2(floor(place));
        float2 share = place - first;
        int2 last = int2((frame.size - 1) / DIVISOR);

        float4 sum = 0;
        float weightSum = 0;
        float4 nearbySum = unknown * UNKNOWN_WEIGHT;
        float nearbyWeightSum = UNKNOWN_WEIGHT;
        for (uint i = 0; i < 4; i++)
        {
            int2 step = int2(i & 1, i >> 1);
            int2 texel = first + step;
            if (any(texel < 0) || any(texel > last))
                continue;

            float3 seen = reconstructPosition(cameraRay(pixelOfLight(texel)), depths[texel]);
            float distance = abs(dot(seen - position, normal));
            float4 seenNormal = normals[texel];
            float4 found = float4(light[texel].rgb, seenNormal.w == MIRROR_WITH_SUN ? 1 : 0);
            float2 shares = select(step == 1, share, 1 - share);
            float weight = shares.x * shares.y + DISTANT_WEIGHT;
            if (distance <= SAME_PLANE && dot(seenNormal.xyz, normal) >= SAME_NORMAL)
            {
                weight *= 1 - distance / SAME_PLANE;
                sum += found * weight;
                weightSum += weight;
            }
            else if (nearbyBlocks > 0)
            {
                weight *= saturate(1 - length(seen - position) / nearbyBlocks);
                nearbySum += found * weight;
                nearbyWeightSum += weight;
            }
        }
        sum += nearbySum / nearbyWeightSum * UNKNOWN_WEIGHT;
        return sum / (weightSum + UNKNOWN_WEIGHT);
    }
};
