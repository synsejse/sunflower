// How the shadow of sun and moon is stored, the way NVIDIA's SIGMA reads and writes it.
module sun_visibility;
import common.frame;
import common.math;

// SIGMA only holds values up to 1, but waves bundle light to more than there is without them.
static const float MAX_SHARE = 4;

// Target.SUN_SHADOW: whether nothing at all is in the light's way, and the share of it that arrives.
public float4 packSunVisibility(bool isClear, float3 share)
{
    return float4(isClear ? 1 : 0, saturate(share / MAX_SHARE));
}

// Undoes it, before SIGMA has had the image.
public float3 tracedSunVisibility(float4 packed)
{
    return packed.yzw * MAX_SHARE;
}

// The same for what is shown, which SIGMA has smoothed if shadows are soft. It returns square roots.
public float3 shownSunVisibility(float4 packed)
{
    bool isSmoothed = frame.sunRadius > 0 && !frame.has(Feature::RawLight);
    return tracedSunVisibility(isSmoothed ? pow2(packed) : packed);
}
