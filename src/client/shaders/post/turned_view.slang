// Where things are in the view of a camera that has only turned. As the eye stays where it is, their depth
// doesn't decide where they end up on screen. All matrices go from clip space to clip space.
module turned_view;
import common.frame;

public static const float NEAR_PLANE = 1;

// Where a point of one view is in another one. Far outside of it, in the right direction, if it is behind it.
public float2 projectedUv(float4x4 toOther, float2 ndc, float depth = NEAR_PLANE)
{
    float4 clip = mul(toOther, float4(ndc, depth, 1));
    return clip.xy / max(clip.w, 1e-3) * 0.5 + 0.5;
}

// The reverse-Z depth in the turned view of what another one shows at a pixel.
public float turnedDepthOf(float4x4 otherToTurned, Texture2D<float> depths, float2 uv)
{
    float depth = depths[pixelAt(uv)];
    // The sky stays as far away as anything can be.
    if (depth <= 0)
        return 0;

    float4 clip = mul(otherToTurned, float4(uv * 2 - 1, depth, 1));
    return clip.w > 0 ? saturate(clip.z / clip.w) : 0;
}
