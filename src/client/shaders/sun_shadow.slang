// Traces one sharp shadow ray from each lit surface of the G-buffer to the sun, the moon or the End's light.
import clouds;
import frame;
import lighting;
import surface;
import terrain;
import tracing;

[[vk::binding(5, 1)]] [[vk::image_format("r8")]] RWTexture2D<float> sunShadowOutput;

// 1 in the light, 0 in shadow, and in between under clouds. Whatever the camera doesn't see of the world still casts a
// shadow.
float lightVisibility(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return 0;

    if (directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return 0;

    VisibleSurface surface = loadVisibleSurface(pixel);
    // Milestone #6
    float light = cloudShadow(surface.position);
    if (frame.sunShadows == 0)
        return light;

    RayQuery<RAY_FLAG_NONE> query;
    return isOccluded(query, surface.rayOrigin(frame.lightDirection), frame.lightDirection,
        MAX_DISTANCE, MASK_OPAQUE | MASK_SHADOW_ONLY) ? 0 : light;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    sunShadowOutput[pixel] = lightVisibility(pixel);
}
