// A visible surface in 16 bytes, for its neighbours and the next frame: FrameTargets.Target.SURFACE_POINT.
module surface_point;
import common.frame;
import common.visible_surface;
import geometry.vertex_light_word;

// Above the 24 bits of the normal.
static const uint FOLIAGE_SHIFT = 24;
static const uint FOLIAGE_MASK = 3;
static const uint ROUGHNESS_SHIFT = 26;
static const float ROUGHNESS_STEPS = 62;

// Where a pixel shows no surface that could be lit.
public static const uint4 NO_SURFACE_POINT = 0;

public uint4 packSurfacePoint(VisibleSurface surface)
{
    // That of a plant itself always points up.
    float3 normal = surface.foliage == Foliage::Plant ? surface.geometricNormal : surface.normal;
    // Never 0, so that no surface looks like none.
    uint roughness = 1 + uint(round(saturate(surface.roughness) * ROUGHNESS_STEPS));
    return uint4(asuint(surface.position),
        packNormal24(normal) | uint(surface.foliage) << FOLIAGE_SHIFT | roughness << ROUGHNESS_SHIFT);
}

public bool isSurfacePoint(uint4 packed)
{
    return packed.w != 0;
}

// Without the light levels, and with the relief of its texture in both normals or in neither.
public VisibleSurface unpackSurfacePoint(uint4 packed)
{
    VisibleSurface surface = {};
    surface.position = asfloat(packed.xyz);
    surface.foliage = Foliage(packed.w >> FOLIAGE_SHIFT & FOLIAGE_MASK);
    surface.geometricNormal = unpackNormal24(packed.w & 0xFFFFFF);
    surface.normal = surface.foliage == Foliage::Plant ? float3(0, 1, 0) : surface.geometricNormal;
    surface.view = normalize(frame.eye - surface.position);
    surface.roughness = ((packed.w >> ROUGHNESS_SHIFT) - 1) / ROUGHNESS_STEPS;
    surface.viewZ = viewDepth(surface.position);
    return surface;
}

// What last frame has left there. Its place is relative to this frame's camera, its depth and view are from back then.
public VisibleSurface unpackPrevSurfacePoint(uint4 packed)
{
    VisibleSurface surface = unpackSurfacePoint(packed);
    surface.view = normalize(frame.prevEye - surface.position);
    surface.viewZ = prevViewDepth(surface.position);
    surface.position -= frame.cameraDelta;
    return surface;
}
