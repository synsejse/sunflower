// The rays that look for light from other surfaces and the sky, for what a surface reflects evenly and, with ReSTIR GI,
// for what a rough one mirrors. Each pixel gets frame.indirectRays of them, one per dispatch: a loop over them would
// slow down even a single one.
module indirect_ray;
import common.frame;
import common.math;
import common.noise;
import common.visible_surface;
import geometry.ray_traversal;
import lighting.indirect.light_path;
import material.brdf;

static const uint RANDOM_STREAM = 6;
// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);
// For the choice between the two.
static const uint2 LOBE_NOISE_OFFSET = uint2(53, 29);

public struct IndirectRay
{
    // More likely the more its light counts.
    public float3 direction;
    // How likely it was, out of all directions.
    public float pdf;
    public Bounce bounce;

    // The `index` counts the rays of this pixel and frame. Up to half of them go where the surface mirrors, by how much
    // of that light is looked for here: `specularShare`.
    public __init(uint2 pixel, VisibleSurface surface, uint index, float specularShare)
    {
        uint sampleIndex = frame.frameIndex * frame.indirectRays + index;
        float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, sampleIndex);
        // Of two rays in a row, never both go where it mirrors.
        float turn = frac(spatiotemporalNoise(pixel + LOBE_NOISE_OFFSET, frame.frameIndex).x + index * 0.5);
        float mirrored = specularShare * 0.5;
        direction = turn < mirrored
            ? mirror(surface, noise)
            : scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        pdf = saturate(dot(surface.normal, direction)) / PI;
        if (mirrored > 0)
            pdf = lerp(pdf, microfacetPdf(surface.normal, surface.view, direction, surface.roughness), mirrored);

        Random random = Random(pixel, sampleIndex, RANDOM_STREAM);
        RayQuery<RAY_FLAG_NONE> query;
        bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random);
    }
};
