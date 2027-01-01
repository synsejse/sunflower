// A surface as the camera sees it, whichever pass has found it.
module visible_surface;
import common.frame;
import common.math;
import geometry.terrain;
import geometry.vertex_light_word;
import material.brdf;

// Of a wave that faces a light which only grazes its puddle, against the flat ground.
static const float MAX_WAVE_GAIN = 4;
static const float GRAZING_COSINE = 1e-3;
// The blades of a plant stand upright and face every way around. This is their cosine to a viewer at the same height,
// on average.
static const float BLADE_VIEW_COSINE = 2 / PI;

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
    // Plants and leaves are None with that setting off.
    public Foliage foliage;
    // Of the dynamic scene, where `normal` may be a vertex's own or a fixed one. On terrain it starts as the
    // triangle's normal, or straight up on plants, before puddles.
    public bool isDynamic;

    // How straight the viewer looks at it. Plants and particles have the normal of the ground whatever way they face,
    // and by that one they would reflect as much as something that is seen from the side.
    public float viewCosine()
    {
        if (foliage == Foliage::Plant)
            return BLADE_VIEW_COSINE;
        return saturate(dot(isDynamic ? geometricNormal : normal, view));
    }

    public float3 rayOrigin(float3 direction)
    {
        return rayOriginOn(position, geometricNormal, direction);
    }

    // How much of the light that `normal` promises from a direction gets past the block's own face. The waves of a
    // puddle turn `normal` towards lights that only graze the face, or shine on its back, where a ray to them would
    // start inside of the block and nothing would stop it. Foliage takes light from behind too.
    public float shareFrom(float3 direction)
    {
        if (isDynamic || foliage != Foliage::None)
            return 1;

        // Rounding decides on which side of a face the light of the End is, or that of the sun at noon.
        float onWave = max(dot(normal, direction), GRAZING_COSINE);
        return saturate(MAX_WAVE_GAIN * max(dot(geometricNormal, direction), 0) / onWave);
    }

    // Whether lighting found for the other surface is worth anything on this one.
    public bool isLike(float3 otherNormal, float otherViewZ, float expectedViewZ)
    {
        return abs(otherViewZ - expectedViewZ) < 0.05 * abs(expectedViewZ) && dot(normal, otherNormal) > 0.9;
    }
};
