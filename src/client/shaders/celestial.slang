// What stands out from the sky: the discs of sun and moon in the Overworld, and the End's stars. Gamma-encoded.
module celestial;
import atmosphere;
import frame;
import noise_texture;

// The cosine of the angle at which a disc ends.
static const float DISC_EDGE = 0.9975;
static const float3 SUN_COLOR = float3(0.9, 0.5, 0.3) * 25;
static const float3 MOON_COLOR = float3(0.38, 0.4, 0.5);
static const uint FULL_MOON = 0;
static const uint NEW_MOON = 4;
// Where the moon's surface lies in the noise image.
static const float MOON_NOISE_OFFSET = 0.617;
static const float STARS_PER_UNIT = 1024;

// Covers the sky behind it.
public struct Disc
{
    public float3 color;
    public float opacity;
};

// Both discs sink into the haze before they reach the horizon.
float horizonFade(float height)
{
    float share = squared(saturate((height + 0.1) * 10));
    return smoothstep(0, 1, share);
}

// Lighter and darker spots that stay on the moon while it moves.
float moonSurface(float3 direction)
{
    float2 position = direction.xz / (direction.y + length(direction.xz));
    position.x += 0.006 * frame.driftSeconds;
    position = position * 0.5 + MOON_NOISE_OFFSET;
    float noise = sampleNoise(position).g + sampleNoise(position * 2.5).g * 0.7 + sampleNoise(position * 5).g * 0.5;
    return max(noise - 0.75, 0) * 1.7;
}

Disc moonDisc(float3 direction, float middleness)
{
    float3 color = MOON_COLOR * (1.2 - (0.2 + 0.2 * easeOut(frame.nightFactor, 2)) * moonSurface(direction));
    float opacity = max(middleness - 0.25, 0) / 0.75 * horizonFade(-frame.sunDirection.y);
    if (frame.moonPhase == FULL_MOON)
        return { color * 4, opacity * (1 - 0.5 * caveFactor()) };

    // Something round lies over the moon, right in its middle when it is new.
    float cover = min(pow(abs(dot(direction, frame.moonCoverDirection)), 750) * 2.45, 1);
    return { color * (frame.moonPhase == NEW_MOON ? 10 : 8.5),
        opacity * squared(1 - cover) * (1 - 0.5 * caveFactor()) };
}

// The Overworld's sun or moon, if either is in this direction.
public Disc celestialDisc(float3 direction)
{
    float cosSun = dot(direction, frame.sunDirection);
    if (abs(cosSun) <= DISC_EDGE)
        return { 0, 0 };

    float middleness = easeOut((abs(cosSun) - DISC_EDGE) / (1 - DISC_EDGE), 2) * (1 - 0.4 * rainFactorSquared());
    if (cosSun < 0)
        return moonDisc(direction, middleness);
    return { SUN_COLOR, squared(middleness) * horizonFade(frame.sunDirection.y) * (1 - 0.65 * caveFactor()) };
}

float starNoise(float2 position)
{
    return frac(sin(dot(position, float2(12.9898, 4.1414))) * 43758.54953);
}

// To add to the End's sky.
public float3 endStars(float3 direction)
{
    float2 position = 0.325 * direction.xz / (abs(direction.y) + length(direction.xz));
    if (direction.y < 0)
        position += 100;
    position = floor(position * STARS_PER_UNIT) / STARS_PER_UNIT;
    float star = starNoise(position) * starNoise(position + 0.1) * starNoise(position + 0.23);
    float3 color = squared(max(star - 0.7, 0)) * END_SKY * 3000;

    float height = abs(direction.y);
    color *= min(squared(1 - height) + 0.015, 0.05) + 0.015;
    // Only as far as there are beams before them.
    float beams = max(200 - abs(68 - frame.cameraWorldPosition.y), 0) / 200;
    return color * pow(smoothstep(0, 0.25, height), min(beams + 0.001, 1));
}
