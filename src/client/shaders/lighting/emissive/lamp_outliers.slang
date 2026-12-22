// Light of emissive blocks without the rare samples that are far brighter than all around them.
module lamp_outliers;
import common.color;
import common.frame;
import common.gbuffer_surface;

// How much brighter the lamp of a pixel may be than the second brightest around it, with Feature.RadianceStyleReuse.
static const float MAX_LAMP_GAIN = 8;
// How far the pixels around it are that it is compared with, and how many of them have to be on the same surface and
// have a lamp.
static const int LAMP_SPACING = 2;
static const uint MIN_ALIKE = 5;
static const uint MIN_LIT = 4;
// What counts as the same surface: the cosine between normals, and the difference in depth relative to it.
static const float MIN_NORMAL_COSINE = 0.9;
static const float MAX_DEPTH_DIFFERENCE = 0.02;

// What Target.EMISSIVE_DIFFUSE has for a pixel, 0 without emissive lights.
public float4 emissiveLightAt(Texture2D<float4> emissiveDiffuse, uint2 pixel)
{
    if (!frame.has(Feature::EmissiveLights))
        return 0;

    float4 light = emissiveDiffuse[pixel];
    if (!frame.has(Feature::RadianceStyleReuse))
        return light;

    float3 normal = normalRoughnessImage[pixel].xyz;
    float viewZ = viewZImage[pixel];
    float brightest = 0;
    float secondBrightest = 0;
    uint alike = 0;
    uint lit = 0;
    for (int y = -1; y <= 1; y++)
    {
        for (int x = -1; x <= 1; x++)
        {
            int2 neighbor = int2(pixel) + int2(x, y) * LAMP_SPACING;
            if (x == 0 && y == 0 || any(neighbor < 0) || any(neighbor >= int2(frame.size)))
                continue;
            if (dot(normalRoughnessImage[neighbor].xyz, normal) < MIN_NORMAL_COSINE
                || abs(viewZImage[neighbor] / viewZ - 1) > MAX_DEPTH_DIFFERENCE)
                continue;

            float brightness = luminance(emissiveDiffuse[neighbor].rgb);
            secondBrightest = max(secondBrightest, min(brightest, brightness));
            brightest = max(brightest, brightness);
            alike++;
            lit += brightness > 0 ? 1 : 0;
        }
    }
    if (alike >= MIN_ALIKE && lit >= MIN_LIT)
        light.rgb *= min(1, MAX_LAMP_GAIN * secondBrightest / max(luminance(light.rgb), 1e-6));
    return light;
}
