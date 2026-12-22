// Lets the relief of a texture show in light that was found for the flat face of its block.
module relief_light;
import common.color;
import common.frame;

// Of a slope that faces a lamp which only grazes the block.
static const float MAX_GAIN = 4;

// What a slope with the normal `relief` gets of diffuse light that `normal` got. `direction` is where that comes from
// on average, times how bright it is. Takes all of it to come from the same height above the face: a beam from the
// side that is brighter, and the rest from all around, which small slopes don't change. Lights on opposite sides
// cancel each other out in the average, so the height can't be found from its length.
public float3 lightOnRelief(float3 light, float3 direction, float3 normal, float3 relief)
{
    float3 average = direction / max(luminance(light), 1e-6);
    average *= min(1, 1 / max(length(average), 1e-6));

    float height = max(dot(average, normal), 1e-3);
    float3 aside = average - height * normal;
    float asideLength = max(length(aside), 1e-6);
    // How far to the side a beam from that height points.
    float beamAside = sqrt(max(1 - height * height, 1e-6));
    float3 beam = aside / asideLength * beamAside + height * normal;

    float gain = clamp(dot(beam, relief) / height, 0, MAX_GAIN);
    return light * lerp(1, gain, min(asideLength / beamAside, 1));
}

// RELAX returns light with a direction as brightness and two color differences.
public float3 fromYCoCg(float3 light)
{
    float even = light.x - light.z;
    return max(float3(even + light.y, light.x + light.z, even - light.y), 0);
}
