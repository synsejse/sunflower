// What NVIDIA's ReSTIR PT asks of a renderer, by the names that its headers call: the surfaces that a path meets, how
// they reflect light, and what a ray sees between them. restir_pt_paths.hlsli has what needs the types of the headers.
module restir_pt_bridge;
import common.frame;
import common.math;
import common.surface_point;
import common.visible_surface;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.direct_light;
import lighting.indirect.light_path;
import lighting.surface_lighting;
import material.brdf;

// How many of the paths go where a surface mirrors, if all that it mirrors is looked for here.
static const float MAX_MIRRORED = 0.5;
// How much of the way to a sample's light is left out of the ray to it, so that it doesn't end on the light itself.
static const float SHORTENED_BY = 1e-3;
static const uint NORMAL_BITS = 0xFFFFFF;

// Of a path: the surface that the camera sees, or one that a ray has hit. Small, as paths keep several of them. RTXDI
// fills its own structs with zeros, which Slang only allows if nothing in them has a constructor.
public struct RAB_Surface
{
    // As in surface_point.slang, relative to this frame's camera.
    public uint4 point;
    // 0 for what a ray has hit.
    public float viewZ;
    // Octahedral, to where its light goes.
    public uint view;
    // The square root of what it reflects evenly, and its sky light. White for what the camera sees, whose color only
    // counts after the denoiser.
    public uint material;

    public static RAB_Surface of(VisibleSurface surface)
    {
        return { packSurfacePoint(surface), surface.viewZ, packSnorm2x16(toOctahedral(surface.view)),
                 packUnorm4x8(float4(1, 1, 1, surface.skyLight)) };
    }

    // From Target.SURFACE_POINT, which has no sky light.
    public static RAB_Surface of(uint4 packed, bool previousFrame)
    {
        VisibleSurface surface = previousFrame ? unpackPrevSurfacePoint(packed) : unpackSurfacePoint(packed);
        uint4 point = isSurfacePoint(packed) ? uint4(asuint(surface.position), packed.w) : NO_SURFACE_POINT;
        return { point, surface.viewZ, packSnorm2x16(toOctahedral(surface.view)), ~0u };
    }

    public static RAB_Surface of(PathVertex vertex, float3 direction, float distance)
    {
        VisibleSurface surface = {};
        surface.position = vertex.position;
        surface.foliage = vertex.surface.foliage;
        surface.geometricNormal = vertex.surface.geometricNormal
            * (dot(vertex.surface.geometricNormal, direction) > 0 ? -1 : 1);
        surface.normal = surface.geometricNormal;
        surface.roughness = 1;
        float3 albedo = vertex.albedo * hazeTransmittance(distance);
        return { packSurfacePoint(surface), 0, packSnorm2x16(toOctahedral(-direction)),
                 packUnorm4x8(float4(sqrt(albedo), vertex.surface.skyLight)) };
    }

    property bool isHit
    {
        get { return viewZ == 0; }
    }

    property float3 albedo
    {
        get { return pow2(unpackUnorm4x8ToFloat(material).rgb); }
    }

    public property VisibleSurface seen
    {
        get
        {
            VisibleSurface surface = unpackSurfacePoint(point);
            surface.view = fromOctahedral(unpackSnorm2x16ToFloat(view));
            surface.viewZ = viewZ;
            surface.skyLight = unpackUnorm4x8ToFloat(material).a;
            return surface;
        }
    }

    // How much of what it mirrors paths look for.
    float specularShare()
    {
        return isHit ? 0 : sharedSpecularShare(seen.roughness);
    }
};

public RAB_Surface RAB_EmptySurface()
{
    return {};
}

public bool RAB_IsSurfaceValid(RAB_Surface surface)
{
    return isSurfacePoint(surface.point);
}

public float3 RAB_GetSurfaceWorldPos(RAB_Surface surface)
{
    return asfloat(surface.point.xyz);
}

public void RAB_SetSurfaceWorldPos(inout RAB_Surface surface, float3 position)
{
    surface.point.xyz = asuint(position);
}

public float3 RAB_GetSurfaceNormal(RAB_Surface surface)
{
    return surface.isHit ? unpackNormal24(surface.point.w) : surface.seen.normal;
}

public void RAB_SetSurfaceNormal(inout RAB_Surface surface, float3 normal)
{
    surface.point.w = surface.point.w & ~NORMAL_BITS | packNormal24(normal);
    // RTXDI makes the sky out of the surface that a path comes from, and a plant's own normal would always point up.
    surface.viewZ = 0;
}

public float3 RAB_GetSurfaceViewDir(RAB_Surface surface)
{
    return fromOctahedral(unpackSnorm2x16ToFloat(surface.view));
}

// Positive in front of the camera, unlike ours.
public float RAB_GetSurfaceLinearDepth(RAB_Surface surface)
{
    return -surface.viewZ;
}

public float RAB_GetSurfaceRoughness(RAB_Surface surface)
{
    return surface.seen.roughness;
}

public typealias RAB_Material = float;

public RAB_Material RAB_GetMaterial(RAB_Surface surface)
{
    return RAB_GetSurfaceRoughness(surface);
}

// Light is resampled before it meets the color of a surface, and RAB_GetPTSampleTargetPdfForSurface knows the rest.
public bool RAB_AreMaterialsSimilar(RAB_Material a, RAB_Material b)
{
    return true;
}

// How likely `scatter` returns a direction, times pi. All that a surface reflects evenly is as much of the light.
float evenShare(VisibleSurface surface, float3 direction)
{
    return surface.foliage == Foliage::Particle ? 0.25 : saturate(dot(surface.normal, direction));
}

// How much of the light from a direction it reflects to the viewer, evenly in x and as a highlight in y.
public float2 reflectedShares(RAB_Surface surface, float3 direction)
{
    VisibleSurface seen = surface.seen;
    float2 shares = float2(evenShare(seen, direction), 0);
    float specularShare = surface.specularShare();
    if (specularShare > 0)
        shares.y = specularShare * specularResponse(seen.normal, seen.view, direction, seen.roughness);
    return shares / PI;
}

// Both together, as samples are picked by them. The highlight counts less, like that of emissive blocks.
public float combinedShare(float2 shares)
{
    return shares.x + shares.y * SPECULAR_IMPORTANCE;
}

public float3 bsdfTimesCosine(RAB_Surface surface, float3 direction)
{
    return surface.albedo * combinedShare(reflectedShares(surface, direction));
}

// A direction for a path to go on in. `lobe` is another random number.
public float3 reflectedDirection(RAB_Surface surface, float lobe, float2 noise)
{
    VisibleSurface seen = surface.seen;
    return lobe < surface.specularShare() * MAX_MIRRORED
        ? mirror(seen, noise)
        : scatter(seen.normal, seen.geometricNormal, seen.foliage, noise);
}

// How likely that returns this one, out of all directions.
public float RAB_SurfaceEvaluateBrdfPdf(RAB_Surface surface, float3 direction)
{
    VisibleSurface seen = surface.seen;
    float pdf = evenShare(seen, direction) / PI;
    float mirrored = surface.specularShare() * MAX_MIRRORED;
    return mirrored > 0 ? lerp(pdf, microfacetPdf(seen.normal, seen.view, direction, seen.roughness), mirrored) : pdf;
}

// How much a surface reflects of light that comes from another place.
public float3 RAB_GetPTSampleTargetPdfForSurface(float3 position, float3 radiance, RAB_Surface surface)
{
    return radiance * bsdfTimesCosine(surface, directionOrZero(position - RAB_GetSurfaceWorldPos(surface)));
}

// For all rays of a shader, see ray_traversal.slang.
public static RayQuery<RAY_FLAG_NONE> query;

public bool RAB_GetConservativeVisibility(RAB_Surface surface, float3 position)
{
    float3 toPosition = position - RAB_GetSurfaceWorldPos(surface);
    float distance = length(toPosition);
    if (distance == 0)
        return true;

    float3 direction = toPosition / distance;
    return !isOccluded(query, surface.seen.rayOrigin(direction), direction, distance * (1 - SHORTENED_BY),
        MASK_INDIRECT);
}

public int2 RAB_ClampSamplePositionIntoView(int2 pixel, bool previousFrame)
{
    return int2(frame.tracedPixel(uint2(max(pixel, 0))));
}

// Which pixels share samples with many others, only for settings that we don't use.
public uint RAB_GetDuplicationMapCount(int2 pixel)
{
    return 0;
}
