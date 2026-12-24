// Reads denoised light so that the edges of faces stay sharp. The jitter of TAA or of an upscaler shows both sides of
// an edge at the same pixel in turns, and the denoisers average their light over time. What they leave there suits
// neither side and has the size of a traced pixel, which an upscaler then draws as saw teeth and thin outlines.
module face_light;
import common.color;
import common.frame;
import common.gbuffer_surface;

// Of the normals, as a cosine, and of the distance from the face's plane, as a share of that to the camera.
static const float MIN_ALIGNMENT = 0.95;
static const float MAX_PLANE_DISTANCE = 0.002;

// The nine pixels around and including one, row by row, each as a bit.
static const uint ALL_PIXELS = 0b111111111;
static const uint MIDDLE_PIXEL = 4;
// Which of the nine lie next to each of them.
static const uint PIXELS_NEXT_TO[9] = {
    0b000011010, 0b000111101, 0b000110010,
    0b011010011, 0b111101111, 0b110010110,
    0b010011000, 0b101111000, 0b010110000
};

// The light of a pixel as far as it belongs to the face that this frame shows there.
public struct FaceLight
{
    uint2 pixel;
    uint sameFace;

    public __init(uint2 pixel, VisibleSurface surface)
    {
        this.pixel = pixel;
        sameFace = 1u << MIDDLE_PIXEL;
        for (uint i = 0; i < 9; i++)
        {
            if (i != MIDDLE_PIXEL && isOnFace(surface, neighbour(i)))
                sameFace |= 1u << i;
        }
    }

    public float4 read(Texture2D<float4> image)
    {
        float4 own = image[pixel];
        if (sameFace == ALL_PIXELS || frame.has(Feature::RawLight))
            return own;

        float4 inside = 0;
        float4 outside = 0;
        float insideWeight = 0;
        float outsideWeight = 0;
        for (uint i = 0; i < 9; i++)
        {
            float4 light = image[neighbour(i)];
            if ((sameFace & (1u << i)) == 0)
            {
                outside += light;
                outsideWeight++;
                continue;
            }

            // Those farthest from the edge are the least mixed.
            float weight = exp2(-2.0 * countbits(PIXELS_NEXT_TO[i] & ~sameFace));
            inside += light * weight;
            insideWeight += weight;
        }
        inside /= insideWeight;
        outside /= outsideWeight;

        // A mix of both sides lies between them. What doesn't is the face's own, such as the shadow in a corner.
        float3 across = outside.xyz - inside.xyz;
        float mixedShare = dot(own.xyz - inside.xyz, across) / max(dot(across, across), 1e-8);
        return lerp(inside, own, smoothstep(0.5, 1.5, abs(mixedShare - 0.5)));
    }

    uint2 neighbour(uint i)
    {
        return clamp(int2(pixel) + int2(i % 3, i / 3) - 1, 0, int2(frame.size) - 1);
    }
};

bool isOnFace(VisibleSurface surface, uint2 pixel)
{
    if (isSky(albedoImage[pixel].a))
        return false;

    VisibleSurface other = loadVisibleSurface(pixel);
    float planeDistance = abs(dot(other.position - surface.position, surface.geometricNormal));
    return other.foliage == surface.foliage && dot(other.geometricNormal, surface.geometricNormal) > MIN_ALIGNMENT
        && planeDistance < MAX_PLANE_DISTANCE * abs(surface.viewZ);
}
