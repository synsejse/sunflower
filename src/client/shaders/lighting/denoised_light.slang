// How Target.DIFFUSE and Target.SPECULAR hold light and the distance that it came from, and how that light comes back
// out of them and out of what NRD makes of them. RELAX takes both as they are. REBLUR keeps colors as YCoCg and the
// distance relative to the depth and the roughness of the surface, as REBLUR_FrontEnd_PackRadianceAndNormHitDist and
// REBLUR_FrontEnd_GetNormHitDist in NRD.hlsli do. Feature.ReblurLight says which.
module denoised_light;
import common.color;
import common.frame;

// A, B and C of nrd::ReblurHitDistanceParameters, as NrdReblurSettings.HIT_DISTANCE_* hand them to NRD: up to how far
// a hit counts, in blocks, from this, this much more per block of depth, and that many times as far on smooth surfaces.
static const float HIT_DISTANCE_BASE = 3;
static const float HIT_DISTANCE_PER_DEPTH = 0.1;
static const float HIT_DISTANCE_SMOOTH_SCALE = 20;

// Each input carries its hit distance in blocks. A lamp alone supplies the whole distance, even on a sky miss.
public float4 toDenoiser(float4 indirect, float4 emissive, float viewZ, float roughness)
{
    float3 light = denoisableLight(indirect.rgb + emissive.rgb);
    float lamp = luminance(denoisableLight(emissive.rgb));
    float total = lamp + luminance(indirect.rgb);
    float share = total > 0 ? lamp / total : 0;
    if (!frame.has(Feature::ReblurLight))
        return float4(light, lerp(indirect.a, emissive.a, share));

    // _NRD_GetSpecMagicCurve: how widely the surface spreads what it reflects.
    float spread = (1 - exp2(-200 * roughness * roughness)) * sqrt(saturate(roughness));
    float reach = (HIT_DISTANCE_BASE + abs(viewZ) * HIT_DISTANCE_PER_DEPTH)
        * lerp(HIT_DISTANCE_SMOOTH_SCALE, 1, spread);
    // Normalize separately so a sky miss cannot push a nearby lamp beyond REBLUR's reach.
    float2 distances = saturate(float2(indirect.a, emissive.a) / reach);
    return float4(toYCoCg(light), lerp(distances.x, distances.y, share));
}

// Linear light from a texel of those images, noisy or denoised.
public float3 fromDenoiser(float4 texel)
{
    return frame.has(Feature::ReblurLight) ? max(fromYCoCg(texel.rgb), 0) : texel.rgb;
}
