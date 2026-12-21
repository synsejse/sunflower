// The light that arrives at the camera from all around. The player's hands are drawn within a step of it, so it is
// what falls on them. hand_light_pass.slang gathers it and hand_pass.slang lights the hands with it.
module eye_light;
import common.frame;
import common.math;

static const uint HARMONICS = 9;
// How much of each band of harmonics a surface gets that reflects evenly, over pi.
static const float DIFFUSE_SHARES[HARMONICS] = { 1, 2.0 / 3, 2.0 / 3, 2.0 / 3, 0.25, 0.25, 0.25, 0.25, 0.25 };

// The first spherical harmonics in a direction: one that is the same all around, three that tell opposite sides
// apart, and five for what is finer than that.
float[HARMONICS] harmonicsIn(float3 direction)
{
    float x = direction.x;
    float y = direction.y;
    float z = direction.z;
    return {
        0.282095,
        0.488603 * y, 0.488603 * z, 0.488603 * x,
        1.092548 * x * y, 1.092548 * y * z, 0.315392 * (3 * z * z - 1), 1.092548 * x * z, 0.546274 * (x * x - y * y)
    };
}

// HandLayerPass.LIGHT_GROUPS. The first element is the running average and one per group follows it.
public static const uint LIGHT_GROUPS = 8;

// 304 bytes each, see HandLayerPass.EYE_LIGHT_BYTES.
public struct EyeLight
{
    // Radiance by direction, as the weight of each harmonic in rgb.
    float4 sphere[HARMONICS];
    // Kept apart so a glossy hand can reflect the world with diffuse GI off and still take light from lamps.
    float4 lamps[HARMONICS];
    // The share of the light from frame.lightDirection that arrives, in rgb.
    public float4 sun;

    public __init()
    {
        for (uint i = 0; i < HARMONICS; i++)
        {
            sphere[i] = 0;
            lamps[i] = 0;
        }
        sun = 0;
    }

    // Adds radiance that fills this solid angle around a direction.
    [mutating]
    public void add(float3 direction, float3 radiance, float solidAngle)
    {
        float harmonics[HARMONICS] = harmonicsIn(direction);
        for (uint i = 0; i < HARMONICS; i++)
            sphere[i].rgb += radiance * solidAngle * harmonics[i];
    }

    // Adds a light that is too small for the harmonics to tell its size. `light` is what a surface that faces it gets,
    // over pi, which is as much as from a radiance of that over a solid angle of pi.
    [mutating]
    public void addSmall(float3 direction, float3 light)
    {
        float harmonics[HARMONICS] = harmonicsIn(direction);
        for (uint i = 0; i < HARMONICS; i++)
            lamps[i].rgb += light * PI * harmonics[i];
    }

    [mutating]
    public void add(EyeLight other)
    {
        for (uint i = 0; i < HARMONICS; i++)
        {
            sphere[i] += other.sphere[i];
            lamps[i] += other.lamps[i];
        }
        sun += other.sun;
    }

    // This light with `share` of the way to another one gone.
    public EyeLight towards(EyeLight other, float share)
    {
        EyeLight result;
        for (uint i = 0; i < HARMONICS; i++)
        {
            result.sphere[i] = lerp(sphere[i], other.sphere[i], share);
            result.lamps[i] = lerp(lamps[i], other.lamps[i], share);
        }
        result.sun = lerp(sun, other.sun, share);
        return result;
    }

    // What arrives from a direction, as blurred as nine numbers leave it.
    public float3 radianceFrom(float3 direction)
    {
        float harmonics[HARMONICS] = harmonicsIn(direction);
        float3 radiance = 0;
        for (uint i = 0; i < HARMONICS; i++)
            radiance += (sphere[i].rgb + lamps[i].rgb) * harmonics[i];
        // Next to something bright, the harmonics dip below nothing.
        return max(radiance, 0);
    }

    // What a surface with this normal reflects evenly of it, over pi.
    public float3 diffuseOn(float3 normal)
    {
        float harmonics[HARMONICS] = harmonicsIn(normal);
        float3 light = 0;
        for (uint i = 0; i < HARMONICS; i++)
        {
            float3 incoming = lamps[i].rgb;
            if (frame.has(Feature::DiffuseGi))
                incoming += sphere[i].rgb;
            light += incoming * harmonics[i] * DIFFUSE_SHARES[i];
        }
        return max(light, 0);
    }
};
