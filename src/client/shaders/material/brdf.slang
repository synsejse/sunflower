// How surfaces reflect light: evenly in all directions, and as a GGX highlight on top.
module brdf;
import common.frame;
import common.math;

// Of nearly everything but metals.
public static const float DEFAULT_REFLECTANCE = 0.5;
// Rougher surfaces reflect about the same as the light that falls on them from all around, so they get no ray for it.
public static const float MAX_TRACED_ROUGHNESS = 0.7;
// Below this a highlight would be too small to hit and too bright to show.
static const float MIN_ALPHA = 0.002;
static const float MAX_HIGHLIGHT = 300;
// Of dry surfaces without Integrated PBR+, where only puddles are smooth.
static const float PLAIN_ROUGHNESS = 0.85;

// What a surface reflects, besides its color and how rough it is.
public struct Gloss
{
    // 1 for metals, which reflect nothing evenly and everything else in their own color.
    public float metalness;
    // Of what isn't metal. The share that it reflects straight on is 0.16 times the square of this.
    public float reflectance;

    public float3 straightOn(float3 albedo)
    {
        return lerp(0.16 * reflectance * reflectance, albedo, metalness);
    }
};

public float roughnessOf(float smoothness)
{
    return (frame.has(Feature::IntegratedPbr) ? 1 : PLAIN_ROUGHNESS) * (1 - smoothness);
}

// The share of light from all around that the highlight reflects to the viewer. Multiplies the specular image, while
// the rest of the light goes on to be reflected diffusely. The fit is _NRD_EnvironmentTerm_Rtg in NRD.hlsli, from
// "Accurate Real-Time Specular Reflections with Radiance Caching" in Ray Tracing Gems.
public float3 specularReflectance(float3 straightOn, float cosView, float roughness)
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
    return saturate(straightOn * scale + bias);
}

// How much of a highlight of the sun or the moon is left to reflection rays that show its disc. The disc only looks as
// bright as the sky shows it, which is enough where the highlight is no wider than the disc.
public float mirrorShare(float roughness)
{
    return 1 - smoothstep(0.08, 0.2, roughness);
}

// What the highlight of a perfect mirror's color makes of light over pi from one direction, including the cosine to
// that direction. specularReflectance has the share of it that a surface reflects.
public float specularResponse(float3 normal, float3 view, float3 light, float roughness)
{
    float cosLight = dot(normal, light);
    float3 halfway = directionOrZero(view + light);
    if (cosLight <= 0 || all(halfway == 0))
        return 0;

    float cosView = max(dot(normal, view), 1e-3);
    float cosHalf = saturate(dot(normal, halfway));
    float alpha = max(roughness * roughness, MIN_ALPHA);
    float alphaSquared = alpha * alpha;

    // The pi in the denominator of GGX cancels out with that of the light.
    float spread = cosHalf * cosHalf * (alphaSquared - 1) + 1;
    float distribution = alphaSquared / (spread * spread);
    float visibility = 0.5 / (cosLight * sqrt(cosView * cosView * (1 - alphaSquared) + alphaSquared)
        + cosView * sqrt(cosLight * cosLight * (1 - alphaSquared) + alphaSquared));
    return min(distribution * visibility, MAX_HIGHLIGHT) * cosLight / specularReflectance(1, cosView, roughness).x;
}

// How likely a microfacet from sampleMicrofacet mirrors the viewer towards this light, out of all directions.
public float microfacetPdf(float3 normal, float3 view, float3 light, float roughness)
{
    float cosView = max(dot(normal, view), 1e-3);
    float cosHalf = saturate(dot(normal, directionOrZero(view + light)));
    float alpha = max(roughness * roughness, MIN_ALPHA);
    float alphaSquared = alpha * alpha;
    float spread = cosHalf * cosHalf * (alphaSquared - 1) + 1;
    return alphaSquared / (TWO_PI * spread * spread
        * (cosView + sqrt(cosView * cosView * (1 - alphaSquared) + alphaSquared)));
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
