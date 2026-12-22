// A surface as the camera sees it, whichever pass has found it.
module visible_surface;
import common.frame;
import geometry.terrain;
import geometry.vertex_light_word;
import material.brdf;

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
    // Of the dynamic scene, where `normal` may be a vertex's own or a fixed one. On terrain it starts as the
    // triangle's normal, or straight up on plants, before texture relief and puddles.
    public bool isDynamic;

    // Whether light is found for the block's own face, and only then meets the relief of its texture, see
    // relief_light.slang. The denoiser would otherwise keep the slopes between texels apart from what is around
    // them, and they would flicker. Reflections need the relief from the start.
    public bool isLitFlat()
    {
        return isLitFlat(foliage, isDynamic, roughness);
    }

    public static bool isLitFlat(Foliage foliage, bool isDynamic, float roughness)
    {
        return frame.has(Feature::SmoothRelief) && !isDynamic && foliage != Foliage::Plant
            && roughness >= MAX_TRACED_ROUGHNESS;
    }

    public float3 rayOrigin(float3 direction)
    {
        return rayOriginOn(position, geometricNormal, direction);
    }

    // Whether no light from a direction falls on it, whatever `normal` says. The relief of a block's texture turns that
    // towards lights which the block's own face is turned away from, and a ray to one of them would start inside of
    // the block, where nothing stops it. Foliage takes light from behind too.
    public bool isTurnedFrom(float3 direction)
    {
        return !isDynamic && foliage == Foliage::None && dot(geometricNormal, direction) <= 0;
    }

    // Whether lighting found for the other surface is worth anything on this one.
    public bool isLike(float3 otherNormal, float otherViewZ, float expectedViewZ)
    {
        return abs(otherViewZ - expectedViewZ) < 0.05 * abs(expectedViewZ) && dot(normal, otherNormal) > 0.9;
    }
};
