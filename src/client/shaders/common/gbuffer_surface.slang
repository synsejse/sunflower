// The surface that the camera sees through a pixel, for all passes after the G-buffer.
module gbuffer_surface;
import common.frame;
import common.refraction;
// Its users get to name what loadVisibleSurface returns.
__exported import common.visible_surface;
import foliage.foliage;
import geometry.terrain;
import geometry.vertex_light_word;

// FrameTargets.SURFACE, the first bindings of these passes.
[[vk::binding(0, 1)]] public Texture2D<float4> albedoImage;
[[vk::binding(1, 1)]] public Texture2D<float4> normalRoughnessImage;
[[vk::binding(2, 1)]] public Texture2D<float> viewZImage;
[[vk::binding(3, 1)]] public Texture2D<float4> surfaceMetaImage;
[[vk::binding(4, 1)]] public Texture2D<float4> motionVectorImage;

// Target.REFRACTION. In set 0, as nearly all of these passes need it.
[[vk::binding(7, 0)]] Texture2D<uint2> refractionImage;

public float4 refractionAt(uint2 pixel, bool sky)
{
    if (!frame.has(Feature::WaterWaves))
        return 0;
    return unpackRefraction(refractionImage[pixel], pixel, sky);
}

// The normal with the relief of a block's texture, which loadVisibleSurface leaves out of a surface that isLitFlat.
public float3 loadReliefNormal(uint2 pixel, VisibleSurface surface)
{
    return surface.isLitFlat() ? unpackNormal(surfaceMetaImage[pixel].rg) : surface.normal;
}

// Meaningless for pixels of the sky.
public VisibleSurface loadVisibleSurface(uint2 pixel)
{
    float3 direction = cameraRay(pixel);
    float4 normalRoughness = normalRoughnessImage[pixel];
    float4 meta = surfaceMetaImage[pixel];

    VisibleSurface surface;
    surface.viewZ = viewZImage[pixel];
    surface.position = reconstructPosition(direction, surface.viewZ) + refractionAt(pixel, false).xyz;
    surface.normal = normalRoughness.xyz;
    surface.geometricNormal = unpackNormal(meta.rg);
    surface.view = -direction;
    surface.roughness = normalRoughness.w;
    surface.skyLight = meta.b;
    surface.blockLight = meta.a;
    float kind = motionVectorImage[pixel].w;
    surface.foliage = decodeFoliage(kind);
    swapPlantNormals(surface.foliage, surface.normal, surface.geometricNormal);
    surface.isDynamic = kind == MOTION_DYNAMIC;
    if (surface.isLitFlat())
        surface.geometricNormal = surface.normal;
    return surface;
}
