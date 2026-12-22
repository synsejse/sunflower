// The rays that look for light from other surfaces and the sky, for what a surface reflects evenly. Each pixel gets
// frame.indirectRays of them, one per dispatch: a loop over them would slow down even a single one.
module indirect_ray;
import common.frame;
import common.noise;
import common.visible_surface;
import geometry.ray_traversal;
import lighting.indirect.light_path;

static const uint RANDOM_STREAM = 6;
// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);

public struct IndirectRay
{
    // More likely the more its light counts, by the cosine to the surface's normal over pi.
    public float3 direction;
    public Bounce bounce;

    // The `index` counts the rays of this pixel and frame.
    public __init(uint2 pixel, VisibleSurface surface, uint index)
    {
        uint sampleIndex = frame.frameIndex * frame.indirectRays + index;
        float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, sampleIndex);
        direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        Random random = Random(pixel, sampleIndex, RANDOM_STREAM);
        RayQuery<RAY_FLAG_NONE> query;
        bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, false, random);
    }
};
