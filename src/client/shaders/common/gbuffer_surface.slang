// The surface that the camera sees through a pixel, for all passes after the G-buffer.
module gbuffer_surface;
import common.frame;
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
[[vk::binding(7, 0)]] public Texture2D<float4> refractionImage;

public struct VisibleSurface
{
    public float3 position;
    public float3 normal;
    public float3 geometricNormal;
    // Unit vector to the camera.
    public float3 view;
    public float roughness;
    public float viewZ;
    public float skyLight;
    public float blockLight;
    // None with that setting off.
    public Foliage foliage;
    // Of the player's own, or held by it. Inside of the player's head, so their rays mustn't meet MASK_SHADOW_ONLY.
    public bool isHand;

    public float3 rayOrigin(float3 direction)
    {
        return rayOriginOn(position, geometricNormal, direction);
    }

    // Whether lighting found for the other surface is worth anything on this one.
    public bool isLike(float3 otherNormal, float otherViewZ, float expectedViewZ)
    {
        return abs(otherViewZ - expectedViewZ) < 0.05 * abs(expectedViewZ) && dot(normal, otherNormal) > 0.9;
    }
};

// Meaningless for pixels of the sky.
public VisibleSurface loadVisibleSurface(uint2 pixel)
{
    float3 direction = cameraRay(pixel);
    float4 normalRoughness = normalRoughnessImage[pixel];
    float4 meta = surfaceMetaImage[pixel];

    VisibleSurface surface;
    surface.viewZ = viewZImage[pixel];
    surface.position = reconstructPosition(direction, surface.viewZ) + refractionImage[pixel].xyz;
    surface.normal = normalRoughness.xyz;
    surface.geometricNormal = unpackNormal(meta.rg);
    surface.view = -direction;
    surface.roughness = normalRoughness.w;
    surface.skyLight = meta.b;
    surface.blockLight = meta.a;
    float motionKind = motionVectorImage[pixel].w;
    surface.foliage = decodeFoliage(motionKind);
    surface.isHand = motionKind >= MOTION_HAND;
    return surface;
}
