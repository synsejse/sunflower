// Anti-aliasing of the HDR picture: finds edges by their brightness and blends across them, as far as the edge is
// about to step to the next row of pixels. After temporal anti-aliasing, that is for what has just come into view or
// moves too fast to be averaged. The method is that of NVIDIA's FXAA 3.11 by Timothy Lottes.
import common.frame;

// Exposed HDR in gamma space, with its brightness in the last component.
[[vk::binding(0, 1)]] Sampler2D<float4> exposedImage;
[[vk::binding(1, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> smoothOutput;

// How much the brightness has to differ, relative to the brightest pixel and at all.
static const float EDGE_THRESHOLD = 0.125;
static const float MIN_EDGE_THRESHOLD = 0.03;
// How much of the blur single pixels and thin lines get, from 0 to 1.
static const float THIN_DETAIL_BLUR = 0.75;
// How far to look for the ends of an edge, in pixels from one step to the next.
static const uint SEARCH_STEPS = 10;
static const float STEP_PIXELS[SEARCH_STEPS] = { 1, 1, 1, 1, 1, 1.5, 2, 2, 4, 8 };

float lumaAt(float2 uv)
{
    return exposedImage.SampleLevel(uv, 0).a;
}

// Walks along the border between two rows of pixels until its brightness is no longer that of the edge. `reached` is
// how many pixels away that is, and the result how much brighter or darker it is there.
float walkAlong(float2 uv, float2 direction, float edgeLuma, float threshold, out float reached)
{
    reached = 0;
    float difference = 0;
    for (uint i = 0; i < SEARCH_STEPS; i++)
    {
        reached += STEP_PIXELS[i];
        difference = lumaAt(uv + direction * reached) - edgeLuma;
        if (abs(difference) >= threshold)
            break;
    }
    return difference;
}

float4 antiAliased(float2 uv)
{
    float2 texel = 1.0 / frame.pictureSize;
    float4 center = exposedImage.SampleLevel(uv, 0);
    float north = lumaAt(uv + texel * float2(0, 1));
    float south = lumaAt(uv + texel * float2(0, -1));
    float east = lumaAt(uv + texel * float2(1, 0));
    float west = lumaAt(uv + texel * float2(-1, 0));
    float brightest = max(center.a, max(max(north, south), max(east, west)));
    float darkest = min(center.a, min(min(north, south), min(east, west)));
    float contrast = brightest - darkest;
    if (contrast < max(MIN_EDGE_THRESHOLD, brightest * EDGE_THRESHOLD))
        return center;

    float northEast = lumaAt(uv + texel * float2(1, 1));
    float northWest = lumaAt(uv + texel * float2(-1, 1));
    float southEast = lumaAt(uv + texel * float2(1, -1));
    float southWest = lumaAt(uv + texel * float2(-1, -1));

    // Pixels that stand out from all around them.
    float average = (2 * (north + south + east + west) + northEast + northWest + southEast + southWest) / 12;
    float thinBlend = smoothstep(0, 1, saturate(abs(average - center.a) / contrast));
    thinBlend = thinBlend * thinBlend * THIN_DETAIL_BLUR;

    float acrossRows = abs(northWest + southWest - 2 * west) + 2 * abs(north + south - 2 * center.a)
        + abs(northEast + southEast - 2 * east);
    float acrossColumns = abs(northWest + northEast - 2 * north) + 2 * abs(west + east - 2 * center.a)
        + abs(southWest + southEast - 2 * south);
    bool isHorizontal = acrossRows >= acrossColumns;

    // To the neighbour on the other side of the edge.
    float2 across = isHorizontal ? float2(0, texel.y) : float2(texel.x, 0);
    float positive = isHorizontal ? north : east;
    float negative = isHorizontal ? south : west;
    float neighbour = positive;
    if (abs(negative - center.a) > abs(positive - center.a))
    {
        across = -across;
        neighbour = negative;
    }

    float2 along = isHorizontal ? float2(texel.x, 0) : float2(0, texel.y);
    float2 border = uv + 0.5 * across;
    float edgeLuma = 0.5 * (center.a + neighbour);
    float threshold = 0.25 * abs(neighbour - center.a);
    float forward, backward;
    float forwardDifference = walkAlong(border, along, edgeLuma, threshold, forward);
    float backwardDifference = walkAlong(border, -along, edgeLuma, threshold, backward);

    // Only the side that the nearer end steps towards gets blended, the more the nearer that end is.
    float nearestDifference = forward < backward ? forwardDifference : backwardDifference;
    bool stepsHere = (nearestDifference < 0) != (center.a < edgeLuma);
    float edgeBlend = stepsHere ? 0.5 - min(forward, backward) / (forward + backward) : 0;
    return exposedImage.SampleLevel(uv + across * max(edgeBlend, thinBlend), 0);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.pictureSize))
        return;

    smoothOutput[pixel] = antiAliased(pictureUv(pixel));
}
