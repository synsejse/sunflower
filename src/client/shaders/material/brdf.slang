// How surfaces reflect light: evenly in all directions, and as a GGX highlight on top. All of them are dielectric here;
// material_response.slang has the metals of Integrated PBR+.
module brdf;
import common.math;

static const float REFLECTANCE = 0.04;
// Below this a highlight would be too small to hit and too bright to show.
static const float MIN_ALPHA = 0.002;

// The share of light from all around that the highlight reflects to the viewer. Multiplies the specular image, while
// the rest of the light goes on to be reflected diffusely. The fit is _NRD_EnvironmentTerm_Rtg in NRD.hlsli, from
// "Accurate Real-Time Specular Reflections with Radiance Caching" in Ray Tracing Gems.
public float specularReflectance(float cosView, float roughness)
{
    float m = saturate(roughness * roughness);
    float4 x = float4(1, cosView, cosView * cosView, cosView * cosView * cosView);
    float4 y = float4(1, m, m * m, m * m * m);

    float2x2 m1 = float2x2(0.99044, -1.28514, 1.29678, -0.755907);
    float3x3 m2 = float3x3(1, 2.92338, 59.4188, 20.3225, -27.0302, 222.592, 121.563, 626.13, 316.627);
    float2x2 m3 = float2x2(0.0365463, 3.32707, 9.0632, -9.04756);
    float3x3 m4 = float3x3(1, 3.59685, -1.36772, 9.04401, -16.3174, 9.22949, 5.56589, 19.7886, -20.2123);

    float bias = dot(mul(m1, x.xy), y.xy) / max(dot(mul(m2, x.xyw), y.xyw), 1e-6);
    float scale = dot(mul(m3, x.xy), y.xy) / max(dot(mul(m4, x.xzw), y.xyw), 1e-6);
    return saturate(REFLECTANCE * scale + bias);
}

// How much of a highlight of the sun or the moon is left to reflection rays that show its disc. The disc only looks as
// bright as the sky shows it, which is enough where the highlight is no wider than the disc.
public float mirrorShare(float roughness)
{
    return 1 - smoothstep(0.08, 0.2, roughness);
}

// What the highlight makes of light over pi from one direction, including the cosine to that direction.
public float specularResponse(float3 normal, float3 view, float3 light, float roughness)
{
    float cosLight = dot(normal, light);
    if (cosLight <= 0)
        return 0;

    float cosView = max(dot(normal, view), 1e-3);
    float3 halfway = directionOrZero(view + light);
    if (all(halfway == 0))
        return 0;

    float cosHalf = saturate(dot(normal, halfway));
    float alpha = max(roughness * roughness, MIN_ALPHA);
    float alphaSquared = alpha * alpha;

    // The pi in the denominator of GGX cancels out with that of the light.
    float spread = cosHalf * cosHalf * (alphaSquared - 1) + 1;
    float distribution = alphaSquared / (spread * spread);
    float visibility = 0.5 / (cosLight * sqrt(cosView * cosView * (1 - alphaSquared) + alphaSquared)
        + cosView * sqrt(cosLight * cosLight * (1 - alphaSquared) + alphaSquared));
    float fresnel = REFLECTANCE + (1 - REFLECTANCE) * pow(1 - saturate(dot(view, halfway)), 5);
    return distribution * visibility * fresnel * cosLight;
}

// Normal of a random microfacet that the viewer sees, in the space where z is the surface's normal. From "Sampling
// Visible GGX Normals with Spherical Caps" by Dupuy and Benyoub.
public float3 sampleMicrofacet(float3 view, float roughness, float2 noise)
{
    float alpha = max(roughness * roughness, MIN_ALPHA);
    float3 stretched = normalize(float3(view.xy * alpha, view.z));
    float angle = TWO_PI * noise.x;
    float z = (1 - noise.y) * (1 + stretched.z) - stretched.z;
    float3 cap = float3(sqrt(saturate(1 - z * z)) * float2(cos(angle), sin(angle)), z);
    float3 halfway = cap + stretched;
    return normalize(float3(halfway.xy * alpha, max(halfway.z, 1e-6)));
}
