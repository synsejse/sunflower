// How surfaces with Complementary Shaders' Integrated PBR+ answer light: its own highlight and Fresnel curves, which have
// little to do with the physical ones in brdf.slang. They are mixed gamma-encoded.
module material_response;
import atmosphere;
import color;
import frame;

// How a surface reflects at different angles, and in which color.
public static const uint FRESNEL_PLAIN = 0;
public static const uint FRESNEL_INTENSE = 1;
public static const uint FRESNEL_COPPER = 2;
public static const uint FRESNEL_GOLD = 3;
public static const uint FRESNEL_REDSTONE = 4;

// The image has no room for more. Ice and metals have about half of it.
static const float MAX_HIGHLIGHT_STRENGTH = 8;
// Less smooth surfaces don't reflect enough to see it.
static const float MIN_SMOOTHNESS = 0.005;
// As far apart as Complementary Shaders' noise sets the reflection rays of the roughest surfaces.
static const float MAX_REFLECTION_ROUGHNESS = 0.35;
// The size of the sun.
static const float SUN_RADIUS_TAN = 0.01;

public struct MaterialResponse
{
    public float highlightSmoothness;
    public float smoothness;
    public uint fresnel;
    public float highlightStrength;

    // For Target.MATERIAL.
    public float4 packed()
    {
        return float4(highlightSmoothness, smoothness, fresnel / 255.0, highlightStrength / MAX_HIGHLIGHT_STRENGTH);
    }

    public __init(float4 packed)
    {
        highlightSmoothness = packed.x;
        smoothness = packed.y;
        fresnel = uint(round(packed.z * 255));
        highlightStrength = packed.w * MAX_HIGHLIGHT_STRENGTH;
    }

    public __init(float highlightSmoothness, float smoothness, uint fresnel, float highlightStrength)
    {
        this.highlightSmoothness = highlightSmoothness;
        this.smoothness = smoothness;
        this.fresnel = fresnel;
        this.highlightStrength = highlightStrength;
    }

    // The share of what is seen on the surface that is a reflection.
    public float reflectance(float cosView)
    {
        float share = (1 - cosView) * 0.7 + 0.3;
        share = fresnel == FRESNEL_PLAIN ? share * share : share * 0.75 + 0.25;
        return share * easeOut(smoothness, 2);
    }

    public float3 reflectionTint()
    {
        switch (fresnel)
        {
        case FRESNEL_COPPER:
            return lerp(float3(0.5, 0.75, 0.5), float3(1, 0.45, 0.3), easeOut(smoothness, 2));
        case FRESNEL_GOLD:
            return float3(1, 0.8, 0.5);
        case FRESNEL_REDSTONE:
            return float3(1, 0.3, 0.2);
        default:
            return 1;
        }
    }

    // Highlight of the sun, the moon or the End's light, where nothing shades the surface.
    public float3 highlight(float3 normal, float3 geometricNormal, float3 view)
    {
        if (frame.lightStrength <= 0)
            return 0;

        float cosLight = dot(normal, frame.lightDirection);
        float facing = max(cosLight, 0) * max(dot(geometricNormal, frame.lightDirection), 0);
        if (facing <= 0)
            return 0;

        float alpha = squared(squared(1.35 - easeOut(highlightSmoothness * 0.9 + 0.1, 2)));
        float cosHalfSquared = sphereCosHalfSquared(cosLight, dot(normal, view), dot(view, frame.lightDirection));
        float spread = cosHalfSquared * (alpha - 1) + 1;
        float distribution = alpha / (3.14159265 * spread * spread);

        float cosLightHalf = saturate(dot(normalize(frame.lightDirection + view), frame.lightDirection));
        float schlick = lerp(exp2((-5.55473 * cosLightHalf - 6.98316) * cosLightHalf), 1, 0.05);
        float brightness = easeOut(facing, 8) * distribution * schlick / max(squared(cosLightHalf), 1e-4);
        brightness /= 0.125 * brightness + 1;
        return highlightColor() * brightness * highlightStrength;
    }
};

// The roughness for reflection rays, as everything else has it. 1 for surfaces without reflections, see isMatte.
public float reflectionRoughness(float smoothness)
{
    return smoothness < MIN_SMOOTHNESS ? 1 : MAX_REFLECTION_ROUGHNESS * (1 - smoothness);
}

// Whether a surface with a roughness of reflectionRoughness reflects nothing.
public bool isMatte(float roughness)
{
    return frame.hasMaterials(MATERIALS_INTEGRATED_PBR) && roughness > 0.99;
}

// The squared cosine between the normal and the halfway vector to the closest point of a round light. From "Decima Engine:
// Advances in Lighting and AA" by Karis and de Carpentier.
float sphereCosHalfSquared(float cosLight, float cosView, float cosViewLight)
{
    float radiusCos = 1 / sqrt(1 + SUN_RADIUS_TAN * SUN_RADIUS_TAN);
    float reflectedCos = 2 * cosLight * cosView - cosViewLight;
    if (reflectedCos >= radiusCos)
        return 1;

    float scale = radiusCos * SUN_RADIUS_TAN / sqrt(1 - reflectedCos * reflectedCos);
    float normalT = scale * (cosView - reflectedCos * cosLight);
    float viewT = scale * (2 * cosView * cosView - 1 - reflectedCos * cosViewLight);
    float triple = sqrt(saturate(1 - cosLight * cosLight - cosView * cosView - cosViewLight * cosViewLight
        + 2 * cosLight * cosView * cosViewLight));

    // One step of Newton's method towards the point where the halfway vector is closest to the normal.
    float normalB = scale * triple;
    float viewB = scale * 2 * triple * cosView;
    float normalSum = cosLight * radiusCos + cosView + normalT;
    float viewSum = cosViewLight * radiusCos + 1 + viewT;
    float p = normalB * viewSum;
    float q = normalSum * viewSum;
    float s = viewB * normalSum;
    float numerator = q * (-0.5 * p + 0.25 * viewB * normalSum);
    float denominator = p * p + s * (s - 2 * p) + normalSum * ((cosLight * radiusCos + cosView) * viewSum * viewSum
        + q * (-0.5 * (viewSum + cosViewLight * radiusCos) - 0.5));
    float twoX = 2 * numerator / max(denominator * denominator + numerator * numerator, 1e-12);
    float sinTheta = twoX * denominator;
    float cosTheta = 1 - twoX * numerator;

    float newCosLight = cosLight * radiusCos + cosTheta * normalT + sinTheta * normalB;
    float newCosViewLight = cosViewLight * radiusCos + cosTheta * viewT + sinTheta * viewB;
    float cosHalf = cosView + newCosLight;
    return saturate(cosHalf * cosHalf / (2 * newCosViewLight + 2));
}

// Of direct light's highlights. Hardly any of the light's own color is left.
float3 highlightColor()
{
    float3 hue = normalize(pow(lightColor(), 0.37));
    float strength = (0.3 + 1.5 * squared(frame.sunVisibility)) * (1 - 0.85 * frame.rainFactor) * frame.lightStrength;
    return hue * strength * highlightStrength() * pow(frame.sunIntensity, 1 / 2.2);
}
