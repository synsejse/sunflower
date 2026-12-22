// What NVIDIA's RTXDI asks of a renderer, by the names that its headers call: the surfaces that it finds light for, and
// what a sample of light is worth on one. Each pass that includes the headers adds RAB_GetGBufferSurface, as only it
// knows its images.
module rtxdi_bridge;
import common.color;
import common.frame;
import common.math;
import common.visible_surface;

// How much longer or shorter the way to a sample's light may be from one surface than from the other, as the share of
// light that it stands for there, and what that counts for at most.
static const float MAX_JACOBIAN = 10;
static const float MAX_USED_JACOBIAN = 3;

public typealias RAB_Material = float;

public struct RAB_Surface
{
    // Relative to this frame's camera, also of last frame's surfaces.
    float3 position;
    public float3 normal;
    float roughness;
    // Positive before the camera, and for last frame's surfaces what it was then.
    float linearDepth;
    bool isValid;

    // From Target.SURFACE_POINT, this frame's.
    public __init(uint4 packed)
    {
        position = asfloat(packed.xyz);
        normal = unpackNormal24(packed.w & 0xFFFFFF);
        roughness = (packed.w >> 24) / 255.0;
        linearDepth = -viewDepth(position);
        isValid = packed.w != 0;
    }

    // From what last frame has left there.
    public static RAB_Surface ofLastFrame(uint4 packed)
    {
        RAB_Surface surface = RAB_Surface(packed);
        surface.linearDepth = -prevViewDepth(surface.position);
        surface.position -= frame.cameraDelta;
        return surface;
    }
};

// For Target.SURFACE_POINT, where 0 is a pixel without a lit surface.
public uint4 packSurfacePoint(VisibleSurface surface)
{
    return uint4(asuint(surface.position),
        packNormal24(surface.normal) | uint(round(saturate(surface.roughness) * 255)) << 24);
}

public RAB_Surface RAB_EmptySurface()
{
    return RAB_Surface(uint4(0));
}

public bool RAB_IsSurfaceValid(RAB_Surface surface)
{
    return surface.isValid;
}

public float3 RAB_GetSurfaceWorldPos(RAB_Surface surface)
{
    return surface.position;
}

public float3 RAB_GetSurfaceNormal(RAB_Surface surface)
{
    return surface.normal;
}

public float RAB_GetSurfaceLinearDepth(RAB_Surface surface)
{
    return surface.linearDepth;
}

public RAB_Material RAB_GetMaterial(RAB_Surface surface)
{
    return surface.roughness;
}

// Only light that surfaces reflect evenly is resampled, before it meets their color.
public bool RAB_AreMaterialsSimilar(RAB_Material a, RAB_Material b)
{
    return true;
}

// How much light a sample of indirect light brings, for the choice between several.
public float RAB_GetGISampleTargetPdfForSurface(float3 position, float3 radiance, RAB_Surface surface)
{
    return luminance(radiance) * saturate(dot(surface.normal, normalize(position - surface.position))) / PI;
}

public bool RAB_ValidateGISampleWithJacobian(inout float jacobian)
{
    if (jacobian > MAX_JACOBIAN || jacobian < 1 / MAX_JACOBIAN)
        return false;

    jacobian = clamp(jacobian, 1 / MAX_USED_JACOBIAN, MAX_USED_JACOBIAN);
    return true;
}

public int2 RAB_ClampSamplePositionIntoView(int2 pixel, bool previousFrame)
{
    return int2(frame.tracedPixel(uint2(max(pixel, 0))));
}
