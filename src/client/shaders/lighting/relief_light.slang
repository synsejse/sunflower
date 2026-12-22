// Lets the relief of a texture show in light that was found for the flat face of its block.
module relief_light;
import common.color;
import common.frame;

// Of a slope that faces a lamp which only grazes the block.
static const float MAX_GAIN = 4;
// How far to the side light comes from on average if all directions give the same, by the cosine that weighs them.
static const float EVEN_DIRECTION = 2.0 / 3;

// What a slope with the normal `relief` gets of diffuse light that `normal` got. `direction` is where that comes from
// on average, times how bright it is. Takes the light for a mix of an even one from all around, which small slopes
// don't change, and a beam from one direction: the only such mix that has the same average.
public float3 lightOnRelief(float3 light, float3 direction, float3 normal, float3 relief)
{
    float3 average = direction / max(luminance(light), 1e-6);
    average *= min(1, 1 / max(length(average), 1e-6));

    // The beam's direction has a length of 1: |average - evenShare * EVEN_DIRECTION * normal| = 1 - evenShare.
    float a = 1 - EVEN_DIRECTION * EVEN_DIRECTION;
    float b = 1 - EVEN_DIRECTION * dot(average, normal);
    float c = 1 - dot(average, average);
    float evenShare = saturate((b - sqrt(max(b * b - a * c, 0))) / a);

    float3 beam = average - evenShare * EVEN_DIRECTION * normal;
    float gain = max(dot(beam, relief), 0) / max(dot(beam, normal), 1e-4);
    return light * lerp(min(gain, MAX_GAIN), 1, evenShare);
}

// RELAX returns light with a direction as brightness and two color differences.
public float3 fromYCoCg(float3 light)
{
    float even = light.x - light.z;
    return max(float3(even + light.y, light.x + light.z, even - light.y), 0);
}
