// Traces one sharp shadow ray from each lit surface of the G-buffer to the sun, the moon or the End's light. Water and
// glass on its way tint the light, foliage ignores very near self-hits, and clouds may dim it.
import atmosphere;
import clouds;
import foliage;
import frame;
import light_word;
import lighting;
import surface;
import translucent_rays;

[[vk::binding(5, 1)]] Texture2D<float4> foliageSunOffsetImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> sunShadowOutput;

// The share of the light that arrives, 0 in shadow. Whatever the camera doesn't see of the world still casts one.
float3 lightVisibility(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return 0;

    // Foliage takes light from behind too.
    Foliage foliage = decodeFoliage(motionVectorImage[pixel].w);
    if (foliage == Foliage::None && directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return 0;

    VisibleSurface surface = loadVisibleSurface(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    float3 tint = foliage != Foliage::None
        ? foliageSunTint(query, surface.position + unpackSunOffset(foliageSunOffsetImage[pixel]), surface.skyLight,
            foliageShadowGap(foliage, surface.geometricNormal, surface.skyLight))
        : sunTint(query, surface.rayOrigin(frame.lightDirection), surface.skyLight);
    return celestialShare(tint) * cloudShadow(surface.position);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    sunShadowOutput[pixel] = float4(lightVisibility(pixel), 1);
}
