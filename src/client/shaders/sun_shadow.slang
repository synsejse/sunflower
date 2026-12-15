// Traces one sharp shadow ray from each lit surface of the G-buffer to the sun, the moon or the End's light.
import foliage;
import frame;
import lighting;
import surface;
import terrain;
import tracing;

[[vk::binding(5, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> sunShadowOutput;

// 1 in the light, 0 in shadow. Whatever the camera doesn't see of the world still casts one.
float lightVisibility(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return 0;

    // --- Milestone #7 ---
    // Foliage takes light from behind too.
    uint foliage = decodeFoliage(motionVectorImage[pixel].w);
    if (foliage == FOLIAGE_NONE && directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return 0;
    // --- Milestone #7 end ---

    if (frame.sunShadows == 0)
        return 1;

    VisibleSurface surface = loadVisibleSurface(pixel);
    RayQuery<RAY_FLAG_NONE> query;
    // --- Milestone #7 ---
    if (foliage != FOLIAGE_NONE)
    {
        return isFoliageShaded(query, surface.rayOrigin(frame.lightDirection), foliage, surface.geometricNormal,
            surface.skyLight) ? 0 : 1;
    }
    // --- Milestone #7 end ---

    return isOccluded(query, surface.rayOrigin(frame.lightDirection), frame.lightDirection,
        MAX_DISTANCE, MASK_OPAQUE | MASK_SHADOW_ONLY) ? 0 : 1;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    sunShadowOutput[pixel] = lightVisibility(pixel);
}
