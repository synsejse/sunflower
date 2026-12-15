// What stands out from the sky: the discs of sun and moon in the Overworld, and the End's stars.
module celestial;
import atmosphere;
import frame;
import noise;

// In radians. Larger than the real ones, which would be a few pixels wide.
static const float SUN_RADIUS = 0.038;
static const float MOON_RADIUS = 0.042;
// The disc would really be hundreds of times brighter than the light it gives, but it only has to look white.
static const float SUN_DISC_GAIN = 5;
static const float3 CORONA_TINT = float3(1.0, 0.72, 0.38);
static const float3 MOON_DISC = float3(0.80, 0.84, 0.94);
static const float3 MOON_HALO = float3(0.60, 0.75, 1.00);
static const float3 EARTHSHINE = float3(0.016, 0.022, 0.036);

static const float CRATER_CELLS = 3.4;
// What sun and moon circle around, matching Atmosphere.ORBIT_TILT. Points north and up.
static const float3 ORBIT_AXIS = float3(0, 0.642788, -0.766044);

// Discs set behind the horizon and drown in rain, but never quite.
float discVisibility(float3 direction)
{
    return smoothstep(-0.015, 0.012, direction.y) * lerp(1, 0.06, frame.rainLevel) * (1 - 0.7 * frame.thunderLevel);
}

// `distance` from the middle of a disc in radii. The edge is one pixel wide, and blurred by rain.
float discCoverage(float distance, float radius)
{
    float edge = frame.pixelSpread / radius + 0.35 * frame.rainLevel;
    return smoothstep(1 + edge, 1 - edge, distance);
}

float3 sunDisc(float3 direction)
{
    float distance = length(direction - frame.sunDirection) / SUN_RADIUS;
    float cosLimb = sqrt(saturate(1 - distance * distance));
    // The edge of the sun is cooler than its middle.
    float3 disc = pow(max(cosLimb, 0.02), float3(0.25, 0.38, 0.55)) * discCoverage(distance, SUN_RADIUS);
    float3 corona = CORONA_TINT * 0.10 * exp(-0.9 * max(distance - 1, 0));
    return SUN_DISC_GAIN * sunlight() * (disc + corona);
}

// Craters as dents of the surface at `position`, in moon radii: xy is how much the surface tilts, z how dark it is.
float3 craters(float2 position)
{
    float2 scaled = position * CRATER_CELLS;
    int2 cell = int2(floor(scaled));
    float3 result = 0;
    for (int y = -1; y <= 1; y++)
    {
        for (int x = -1; x <= 1; x++)
        {
            int2 neighbor = cell + int2(x, y);
            float3 random = cellNoise(int3(neighbor, 7));
            float radius = lerp(0.10, 0.42, random.z * random.z);
            float2 offset = scaled - (neighbor + 0.2 + 0.6 * random.xy);
            float distance = length(offset) / radius;
            // A bowl that rises to a rim and falls off outside of it.
            float slope = distance * smoothstep(1.0, 0.75, distance) - 0.6 * smoothstep(0.8, 1.05, distance)
                * smoothstep(1.5, 1.05, distance);
            result.xy += offset / max(length(offset), 1e-4) * slope;
            result.z = max(result.z, smoothstep(1.0, 0.7, distance));
        }
    }
    return result;
}

float3 moonDisc(float3 direction)
{
    float3 moon = -frame.sunDirection;
    if (dot(direction, moon) <= 0)
        return 0;

    // East along the moon's path, and north across it.
    float3 east = cross(ORBIT_AXIS, moon);
    float2 position = float2(dot(direction, east), dot(direction, ORBIT_AXIS)) / MOON_RADIUS;
    float distance = length(position);
    float3 halo = MOON_HALO * moonBrightness() * (0.10 * exp(-1.3 * max(distance - 1, 0))
        + 0.030 * exp(-0.22 * max(distance - 1, 0)));
    float coverage = discCoverage(distance, MOON_RADIUS);
    if (coverage <= 0)
        return halo;

    // The sun lights the moon from behind the viewer when it is full and then goes around it, from the east while it
    // wanes.
    float phaseAngle = frame.moonPhase * (PI / 4);
    float3 light = float3(sin(phaseAngle), 0, cos(phaseAngle));
    float3 normal = float3(position, sqrt(saturate(1 - distance * distance)));
    float3 crater = craters(position);
    float3 relief = normalize(normal + float3(crater.xy * 0.22, 0));
    float lit = smoothstep(-0.05, 0.28, dot(relief, light)) * smoothstep(-0.12, 0.08, dot(normal, light));

    float maria = smoothstep(0.42, 0.66, valueNoise(normal * 2.1 + 11.5) * 0.7 + valueNoise(normal * 5.3 + 3.7) * 0.3);
    float albedo = (1 - 0.55 * maria) * (1 - 0.16 * crater.z);
    float darkSide = 0.35 + 0.65 * (1 - light.z) * 0.5;
    return halo + (MOON_DISC * lit + EARTHSHINE * darkSide) * albedo * coverage;
}

// One star at most in each cell of a grid around the viewer, where the unit sphere passes close to the cell's middle.
// There a star's whole disc lies in its own cell, so that no neighbours have to be searched and nothing is cut off.
float3 starLayer(float3 direction, float gridRadius, float density, float brightness)
{
    static const float SHELL = 0.2;
    static const float STAR_RADIUS = 0.11;

    float3 position = direction * gridRadius;
    int3 cell = int3(floor(position));
    float3 random = cellNoise(cell);
    float3 star = cell + 0.5 + (random - 0.5) * 0.4;
    if (abs(length(star) - gridRadius) > SHELL)
        return 0;

    float3 traits = cellNoise(cell + 4096);
    if (traits.x > density)
        return 0;

    float glow = smoothstep(STAR_RADIUS, 0, length(position - normalize(star) * gridRadius));
    float twinkle = 0.75 + 0.25 * sin(frame.seconds * (0.8 + 2.5 * random.x) + 2 * PI * random.y);
    float3 color = lerp(float3(0.62, 0.45, 1.0), float3(1.0, 0.92, 1.0), traits.y);
    return color * brightness * (0.2 + traits.z * traits.z) * glow * twinkle;
}

float3 endStars(float3 direction)
{
    float3 stars = starLayer(direction, 38, 0.30, 1.6) + starLayer(direction.zxy, 74, 0.35, 0.5);
    return stars * lerp(0.12, 1, smoothstep(0.03, 0.35, abs(direction.y)));
}

// To add to the sky for whoever looks straight at it. Too small and bright for rays that only sample the sky.
public float3 celestialDetail(float3 direction)
{
    switch (frame.dimension)
    {
    case DIM_OVERWORLD:
        return (sunDisc(direction) + moonDisc(direction)) * discVisibility(direction);
    case DIM_END:
        return endStars(direction);
    default:
        return 0;
    }
}
