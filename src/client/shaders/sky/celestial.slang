// What stands out from the sky: the discs of sun and moon in the Overworld, and the End's stars and flashes.
// Gamma-encoded. The Overworld's stars are in night_sky.slang.
module celestial;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import sky.atmosphere;

// The cosine of the angle at which a disc ends.
static const float DISC_EDGE = 0.9975;
static const float3 SUN_COLOR = float3(0.9, 0.5, 0.3) * 25;
static const float3 MOON_COLOR = float3(0.38, 0.4, 0.5);
static const uint FULL_MOON = 0;
static const uint NEW_MOON = 4;
// Where the moon's surface lies in the noise image.
static const float MOON_NOISE_OFFSET = 0.617;
public static const float STARS_PER_UNIT = 1024;

// Covers the sky behind it.
public struct Disc
{
    public float3 color;
    public float opacity;
};

// Both discs sink into the haze on the horizon, bottom first. There may be no ground that hides them.
float horizonFade(float3 direction)
{
    static const float GONE = -0.03;
    static const float CLEAR = 0.05;
    return smoothstep(GONE, CLEAR, direction.y);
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
    float opacity = max(middleness - 0.25, 0) / 0.75 * horizonFade(direction);
    if (frame.moonPhase == FULL_MOON)
        return { color * 4, opacity * (1 - 0.5 * skyPalette.caveShare) };

    // Something round lies over the moon, right in its middle when it is new.
    float cover = min(pow(abs(dot(direction, frame.moonCoverDirection)), 750) * 2.45, 1);
    return { color * (frame.moonPhase == NEW_MOON ? 10 : 8.5),
        opacity * pow2(1 - cover) * (1 - 0.5 * skyPalette.caveShare) };
}

// The Overworld's sun or moon, if either is in this direction.
public Disc celestialDisc(float3 direction)
{
    float cosSun = dot(direction, frame.sunDirection);
    if (abs(cosSun) <= DISC_EDGE)
        return { 0, 0 };

    float middleness = easeOut((abs(cosSun) - DISC_EDGE) / (1 - DISC_EDGE), 2) * (1 - 0.4 * pow2(frame.rainFactor));
    if (cosSun < 0)
        return moonDisc(direction, middleness);
    return { SUN_COLOR, pow2(middleness) * horizonFade(direction) * (1 - 0.65 * skyPalette.caveShare) };
}

public float starNoise(float2 position)
{
    return frac(sin(dot(position, float2(12.9898, 4.1414))) * 43758.54953);
}

// In gamma space, before the sky or its reflection adds the light. Give stars less of a lift than the
// broad glow of the aurora, as a single star can cover just a pixel.
public float3 nightHighlight(float3 color, float strength)
{
    static const float FAINT = 0.1;
    static const float BRIGHT = 0.6;
    float share = smoothstep(FAINT, BRIGHT, luma(color));
    return color * (1 + strength * share);
}

public static const float STAR_HIGHLIGHT = 0.55;

// Of the stars that light up a whole cell of the projected sky, before any color. Most cells have none.
public float starBrightness(float2 cell)
{
    float2 position = cell / STARS_PER_UNIT;
    return pow2(max(starNoise(position) * starNoise(position + 0.1) * starNoise(position + 0.23) - 0.7, 0));
}

// The light of a cell, gamma-encoded.
public interface IStars
{
    float3 inCell(float2 cell);
};

// What a pixel shows of them that sees a part of the sky `spread` wide, with cells of 1 / `scale`. Weighs the four
// nearest cells by how much of the pixel they cover, in the same gamma space as the sky, so that no star comes and goes
// as the camera turns. Where that part is wider than a cell, as on rippled water, each star is as much fainter, except
// for the width of the pixel itself: the jitter of the camera already spreads them over that.
public float3 starsAround<S : IStars>(S stars, float2 position, float scale, float spread)
{
    float pixel = frame.pixelSpread * scale;
    float width = max(spread * scale, pixel);
    float2 cell = floor(position - 0.5);
    float2 share = saturate((position - cell - 1) / min(width, 1) + 0.5);
    float3 upper = lerp(stars.inCell(cell), stars.inCell(cell + float2(1, 0)), share.x);
    float3 lower = lerp(stars.inCell(cell + float2(0, 1)), stars.inCell(cell + 1), share.x);
    return lerp(upper, lower, share.y) * pow2(max(pixel, 1) / max(width, 1));
}

struct EndStars : IStars
{
    float3 color;

    float3 inCell(float2 cell)
    {
        return nightHighlight(starBrightness(cell) * color, STAR_HIGHLIGHT);
    }
};

// To add to the End's sky. `spread` as for starsAround.
public float3 endStars(float3 direction, float spread)
{
    static const float SCALE = 0.325 * STARS_PER_UNIT;
    static const float UNDERSIDE_OFFSET = 100 * STARS_PER_UNIT;
    float scale = SCALE / (abs(direction.y) + length(direction.xz));
    float2 position = direction.xz * scale;
    if (direction.y < 0)
        position += UNDERSIDE_OFFSET;

    float3 color = endSky() * 3000;
    float height = abs(direction.y);
    color *= min(pow2(1 - height) + 0.015, 0.05) + 0.015;
    // Only as far as there are beams before them.
    float beams = max(200 - abs(68 - frame.cameraWorldPosition.y), 0) / 200;
    color *= pow(smoothstep(0, 0.25, height), min(beams + 0.001, 1));
    return starsAround(EndStars(color), position, scale, spread);
}

// Vanilla's flash sprite is this wide from its middle to its edge at distance 1, and fades like a bell curve.
static const float FLASH_RADIUS = 0.6;
static const float FLASH_FALLOFF = 5.5;
// As bright as vanilla's, but in the colors that the flash gives to the beams and the island.
static const float FLASH_BRIGHTNESS = 0.3;

// To add to the End's sky. Complementary hides the flash itself and only shows its light.
public float3 endFlash(float3 direction)
{
    float towards = dot(direction, frame.endFlashDirection);
    if (frame.endFlashIntensity <= 0 || towards <= 0)
        return 0;

    float tangentSquared = 1 / pow2(towards) - 1;
    float brightness = exp(-FLASH_FALLOFF * tangentSquared / pow2(FLASH_RADIUS));
    return END_FLASH * FLASH_BRIGHTNESS * frame.endFlashIntensity * brightness;
}
