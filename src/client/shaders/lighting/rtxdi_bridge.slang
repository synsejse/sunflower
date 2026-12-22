// What NVIDIA's RTXDI asks of a renderer, by the names that its headers call: the surfaces that it finds light for, the
// emissive blocks that give it, and what a sample of either kind of light is worth on a surface. Each pass that
// includes the headers adds RAB_GetGBufferSurface, as only it knows its images.
module rtxdi_bridge;
import common.color;
import common.frame;
import common.math;
import common.noise;
import common.surface_point;
import common.visible_surface;
import lighting.direct_light;
import lighting.emissive.light_grid;
import material.brdf;

// How much longer or shorter the way to a sample's light may be from one surface than from the other, as the share of
// light that it stands for there, and what that counts for at most.
static const float MAX_JACOBIAN = 10;
static const float MAX_USED_JACOBIAN = 3;

public typealias RAB_Material = float;

public struct RAB_Surface
{
    VisibleSurface seen;
    bool isValid;

    public __init(VisibleSurface surface)
    {
        seen = surface;
        isValid = true;
    }

    // From Target.SURFACE_POINT, this frame's.
    public __init(uint4 packed)
    {
        seen = unpackSurfacePoint(packed);
        isValid = isSurfacePoint(packed);
    }

    // From what last frame has left there.
    public static RAB_Surface ofLastFrame(uint4 packed)
    {
        RAB_Surface surface = RAB_Surface(unpackPrevSurfacePoint(packed));
        surface.isValid = isSurfacePoint(packed);
        return surface;
    }
};

public RAB_Surface RAB_EmptySurface()
{
    return RAB_Surface(NO_SURFACE_POINT);
}

public bool RAB_IsSurfaceValid(RAB_Surface surface)
{
    return surface.isValid;
}

public float3 RAB_GetSurfaceWorldPos(RAB_Surface surface)
{
    return surface.seen.position;
}

public float3 RAB_GetSurfaceNormal(RAB_Surface surface)
{
    return surface.seen.normal;
}

// Positive in front of the camera, unlike ours.
public float RAB_GetSurfaceLinearDepth(RAB_Surface surface)
{
    return -surface.seen.viewZ;
}

public RAB_Material RAB_GetMaterial(RAB_Surface surface)
{
    return surface.seen.roughness;
}

// Light is resampled before it meets the color of a surface, and RAB_GetLightSampleTargetPdfForSurface knows the rest.
public bool RAB_AreMaterialsSimilar(RAB_Material a, RAB_Material b)
{
    return true;
}

public int2 RAB_ClampSamplePositionIntoView(int2 pixel, bool previousFrame)
{
    return int2(frame.tracedPixel(uint2(max(pixel, 0))));
}

// An emitter, whose index is its key in light_grid.slang. Without a range if it is gone.
public typealias RAB_LightInfo = Emitter;

public struct RAB_LightSample
{
    public Emitter emitter;
    public float3 point;
};

public RAB_LightInfo RAB_EmptyLightInfo()
{
    return {};
}

public RAB_LightSample RAB_EmptyLightSample()
{
    return {};
}

// All that is known of last frame's lights is their keys.
public RAB_LightInfo RAB_LoadLightInfo(uint index, bool previousFrame)
{
    Emitter emitter;
    emitterOf(index, emitter);
    return emitter;
}

// Below 0 if there is no such light in the other frame.
public int RAB_TranslateLightIndex(uint index, bool currentToPrevious)
{
    Emitter emitter;
    bool exists = currentToPrevious ? !isNewEmitter(index) : emitterOf(index, emitter);
    return exists ? int(index) : -1;
}

public RAB_LightSample RAB_SamplePolymorphicLight(RAB_LightInfo light, RAB_Surface surface, float2 uv)
{
    return { light, light.samplePoint(uv) };
}

// How much light a sample of an emissive block brings, for the choice between several.
public float RAB_GetLightSampleTargetPdfForSurface(RAB_LightSample sample, RAB_Surface surface)
{
    if (sample.emitter.range <= 0)
        return 0;
    return importance(surface.seen, directSpecularShare(surface.seen.roughness), sample.emitter, sample.point);
}

// The same for indirect light.
public float RAB_GetGISampleTargetPdfForSurface(float3 position, float3 radiance, RAB_Surface surface)
{
    VisibleSurface seen = surface.seen;
    float3 direction = normalize(position - seen.position);
    float share = saturate(dot(seen.normal, direction));
    float specularShare = sharedSpecularShare(seen.roughness);
    if (specularShare > 0)
        share += specularShare * SPECULAR_IMPORTANCE
            * specularResponse(seen.normal, seen.view, direction, seen.roughness);
    return luminance(radiance) * share / PI;
}

public bool RAB_ValidateGISampleWithJacobian(inout float jacobian)
{
    if (jacobian > MAX_JACOBIAN || jacobian < 1 / MAX_JACOBIAN)
        return false;

    jacobian = clamp(jacobian, 1 / MAX_USED_JACOBIAN, MAX_USED_JACOBIAN);
    return true;
}

// Where neighbours are, in a disc of radius 1. RTXDI reads this from a buffer of so many.
public static const uint NEIGHBOR_OFFSETS = 8192;

public struct NeighborOffsets
{
    public __subscript(uint index) -> float2
    {
        get
        {
            // The R2 low-discrepancy sequence.
            return concentricDisc(frac(0.5 + index * float2(0.7548776662, 0.5698402910)));
        }
    }
};
public static const NeighborOffsets neighborOffsets = {};
