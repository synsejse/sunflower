// The highlight of the sun, the moon or the End's light on anything smooth, as Complementary Shaders draws it. It has
// little to do with the physical one in brdf.slang, and is added to gamma-encoded colors.
module celestial_highlight;
import common.frame;
import common.math;
import sky.atmosphere;

// The size of the sun.
static const float LIGHT_RADIUS_TAN = 0.01;

// The squared cosine between the normal and the halfway vector to the closest point of a round light. From "Decima
// Engine: Advances in Lighting and AA" by Karis and de Carpentier.
float roundLightCosHalfSquared(float cosLight, float cosView, float cosViewLight)
{
    float radiusCos = 1 / sqrt(1 + LIGHT_RADIUS_TAN * LIGHT_RADIUS_TAN);
    float reflectedCos = 2 * cosLight * cosView - cosViewLight;
    if (reflectedCos >= radiusCos)
        return 1;

    float scale = radiusCos * LIGHT_RADIUS_TAN / sqrt(max(1 - reflectedCos * reflectedCos, 1e-7));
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
    return saturate(cosHalf * cosHalf / max(2 * newCosViewLight + 2, 1e-6));
}

// Where nothing shades the surface. `view` points to the viewer, `smoothness` is that of
// IpbrMaterial.highlightSmoothness.
public float3 celestialHighlight(float3 normal, float3 geometricNormal, float3 view, float smoothness)
{
    float3 light = frame.lightDirection;
    float cosLight = dot(normal, light);
    float facing = max(cosLight, 0) * max(dot(geometricNormal, light), 0);
    if (frame.lightStrength <= 0 || facing <= 0)
        return 0;

    float alpha = pow4(1.35 - easeOut(smoothness * 0.9 + 0.1, 2));
    float cosHalfSquared = roundLightCosHalfSquared(cosLight, dot(normal, view), dot(view, light));
    float spread = cosHalfSquared * (alpha - 1) + 1;
    float distribution = alpha / (PI * spread * spread);

    // Straight towards the light there is no halfway vector.
    float cosLightHalf = saturate(dot(normalize(light + view + 1e-6), light));
    float schlick = lerp(exp2((-5.55473 * cosLightHalf - 6.98316) * cosLightHalf), 1, 0.05);
    float brightness = easeOut(facing, 8) * distribution * schlick / max(pow2(cosLightHalf), 1e-4);
    return skyPalette.highlight * (brightness / (0.125 * brightness + 1));
}
