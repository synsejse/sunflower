// Traces one sharp shadow ray from each lit surface of the G-buffer to the sun, the moon or the End's light. Water and
// glass on its way tint the light, foliage ignores very near self-hits, and clouds may dim it.
import clouds;
import foliage;
import frame;
import lighting;
import surface;
import terrain;
import tracing;
import translucent_rays;

// Milestone #7
[[vk::binding(5, 1)]] Texture2D<float4> foliageSunOffsetImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> sunShadowOutput;

// The share of the light that arrives, 0 in shadow. Whatever the camera doesn't see of the world still casts one.
float3 lightVisibility(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return 0;

    // --- Milestone #7 ---
    // Foliage takes light from behind too.
    uint foliage = decodeFoliage(motionVectorImage[pixel].w);
    if (foliage == FOLIAGE_NONE && directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return 0;
    // --- Milestone #7 end ---

    VisibleSurface surface = loadVisibleSurface(pixel);
    // Milestone #6
    float light = cloudShadow(surface.position);
    if (frame.sunShadows == 0)
        return light;

    RayQuery<RAY_FLAG_NONE> query;
    // --- Milestone #7 ---
    if (foliage != FOLIAGE_NONE)
    {
        float3 origin = surface.position + unpackSunOffset(foliageSunOffsetImage[pixel]);
        return isFoliageShaded(query, origin, foliage, surface.geometricNormal, surface.skyLight) ? 0 : light;
    }
    // --- Milestone #7 end ---

    return sunShare(query, surface.rayOrigin(frame.lightDirection), surface.skyLight) * light;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    sunShadowOutput[pixel] = float4(lightVisibility(pixel), 1);
}
