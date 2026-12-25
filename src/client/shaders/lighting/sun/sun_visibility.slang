// How the shadow of sun and moon is stored, the way NVIDIA's SIGMA reads and writes it.
module sun_visibility;
import common.frame;
import common.math;

// SIGMA only holds values up to 1, but waves bundle light to more than there is without them.
static const float MAX_SHARE = 4;

// Target.SUN_SHADOW: how much light arrives of the color with the most, and the share of each. The first is all by
// which SIGMA notices a moving shadow and forgets where it was. SIGMA_FrontEnd_PackTranslucency only has 1 there if
// nothing at all is in the way, and shadows would leave a trail of noise under water, below leaves and behind plants.
public float4 packSunVisibility(float3 share)
{
    return float4(saturate(max(share.r, max(share.g, share.b))), saturate(share / MAX_SHARE));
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
