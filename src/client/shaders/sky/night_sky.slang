// What Complementary Unbound puts into the Overworld's sky on special occasions: stars and nebulae at night, aurora
// borealis in snowy biomes at full moon, and rainbows after rain. All of it is gamma-encoded and added to the sky: the
// stars behind the moon, the rest before it.
module night_sky;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import sky.atmosphere;
import sky.celestial;

// Too little to see, so not worth working out.
static const float MIN_VISIBILITY = 1e-3;

static const float3 STAR_COLOR = float3(0.38, 0.4, 0.5) * 40;
// How fast the stars drift to the side, in their own units.
static const float STAR_DRIFT = 0.006;

static const uint NEBULA_OCTAVES = 5;
static const float NEBULA_SCALE = 3.5;
static const float4 NEBULA_BLUE = float4(0.41, 0.64, 0.97, 0.4);
static const float4 NEBULA_ORANGE = float4(0.81, 0.55, 0.21, 0.2);
static const float4 NEBULA_WHITE = float4(0.51, 0.81, 0.98, 1.0);
// In gamma space, the brightness at which the gain is greatest and the limit on the added light.
static const float NEBULA_MIDDLE = 0.16;
static const float NEBULA_GLOW = 1.5;
// Sine of the elevation where the gas reaches full brightness.
static const float NEBULA_FULL_HEIGHT = 0.85;

// How many curtains of light lie behind each other.
public static const uint AURORA_STEPS = 25;
// Enough for reflections.
public static const uint AURORA_STEPS_REFLECTED = 10;
static const float AURORA_NOISE_SCALE = 0.0007;

// The cosine of the angle between the light and the inside of the bow, and how much more it is on the outside.
static const float RAINBOW_EDGE = -0.75;
static const float RAINBOW_WIDTH = 0.0625;
// In shares of the render distance. Rainbows fade in up to there, so that they seem to stand behind the land.
static const float RAINBOW_DISTANCE = 0.9;

// Sine whose argument stays small, as the noise below depends on how it is rounded.
float wrappedSin(float x)
{
    return sin(x - TWO_PI * floor(x / TWO_PI));
}

float wrappedCos(float x)
{
    return cos(x - TWO_PI * floor(x / TWO_PI));
}

// Where a direction lies on the plane that stars and nebulae are drawn on. They are more evenly spread the higher
// `sphereness` is.
float2 starPosition(float3 direction, float sphereness)
{
    float2 position = direction.xz / (direction.y + length(direction.xz) * sphereness);
    position.x += STAR_DRIFT * frame.nightSkySeconds;
    return position;
}

// A star occupies one square on the projected sky. Apply the brightness threshold before filtering or an
// isolated star disappears between samples.
float3 starLight(float2 cell, float visibility)
{
    float2 position = cell / STARS_PER_UNIT;
    float star = starNoise(position) * starNoise(position + 0.1) * starNoise(position + 0.23);
    return nightHighlight(pow2(max(star - 0.7, 0)) * visibility * STAR_COLOR, STAR_HIGHLIGHT);
}

// `spread` is how wide a pixel is at distance 1.
public float3 nightStars(float3 direction, float spread)
{
    if (!frame.has(Feature::Stars) || direction.y <= 0)
        return 0;

    float cosSun = dot(direction, frame.sunDirection);
    float visibility = min(direction.y * 3, 1) * max(1 - pow(abs(cosSun) * 1.002, 100), 0);
    visibility *= (1 - frame.rainFactor) * pow8(1 - frame.noonFactor) * (1 - 0.5 * frame.sunVisibility);
    visibility *= 1 - skyPalette.caveShare;
    if (visibility < MIN_VISIBILITY)
        return 0;

    static const float SCALE = 0.2 * STARS_PER_UNIT;
    float2 position = starPosition(direction, 0.5) * SCALE;

    // A traced pixel spans more of the sky when upscaling. Weigh the four nearest cells by how much
    // of the pixel they cover, in the same gamma space as the sky. Limit the footprint to one cell.
    float width = spread * SCALE / (direction.y + 0.5 * length(direction.xz));
    visibility *= starShare(width);
    width = min(1, width);
    float2 cell = floor(position - 0.5);
    float2 share = saturate((position - cell - 1) / width + 0.5);
    float3 upper = lerp(starLight(cell, visibility), starLight(cell + float2(1, 0), visibility), share.x);
    float3 lower = lerp(starLight(cell + float2(0, 1), visibility), starLight(cell + 1, visibility), share.x);
    return lerp(upper, lower, share.y);
}

float nebulaHash(float2 position)
{
    return frac(wrappedSin(dot(position, float2(23.5, 44.0))) * 42350.45);
}

float nebulaNoise(float2 position)
{
    float2 cell = floor(position);
    float2 weights = smoothstep(0, 1, position - cell);
    float2 near = float2(nebulaHash(cell), nebulaHash(cell + float2(1, 0)));
    float2 far = float2(nebulaHash(cell + float2(0, 1)), nebulaHash(cell + 1));
    float2 rows = lerp(near, far, weights.y);
    return lerp(rows.x, rows.y, weights.x);
}

// Several octaves of noise without the part below `minimum`.
float nebulaCloud(float2 position, float minimum)
{
    float value = 0;
    float share = 0.5;
    for (uint i = 0; i < NEBULA_OCTAVES; i++)
    {
        value += nebulaNoise(position) * share;
        position *= 2;
        share *= 0.5;
    }
    return (smoothstep(minimum, 1, value) - minimum) / (1 - minimum);
}

// Clouds of gas that drift and change so slowly that each night has its own. By flytrap,
// https://godotshaders.com/shader/2d-nebula-shader/. `spread` as for the stars.
public float3 nightNebula(float3 direction, float spread)
{
    if (!frame.has(Feature::NightNebulae))
        return 0;

    float height = max(direction.y, 0);
    float altitude = smoothstep(0, NEBULA_FULL_HEIGHT, height);
    float visibility = altitude * pow2(min(frame.nightFactor * 2, 1)) * (1 - frame.rainFactor) - blindnessOrDarkness();
    if (visibility < MIN_VISIBILITY)
        return 0;

    float2 position = starPosition(direction, 0.75);
    float time = frame.nightSkySeconds * 0.003 + 15;
    float drift = time * 5;
    float2 swirl = float2(wrappedSin(0.07 * drift), wrappedCos(0.06 * drift)) * drift;
    float2 whiteSwirl = float2(wrappedSin(0.07 * drift), wrappedCos(0.07 * drift)) * drift;
    float tide = 0.05 * wrappedSin(time);
    float whiteTide = 0.06 * wrappedCos(0.3 * time);

    float2 scaled = NEBULA_SCALE * position;
    float4 nebula = float4(0, 0, 0, 0.5 + 0.2 * wrappedSin(0.23 * time + position.x - position.y));
    nebula += nebulaCloud(scaled + float2(0.027, 0.025) * swirl, 0.24 + tide) * NEBULA_BLUE;
    nebula += smoothstep(0, 1, nebulaCloud((scaled + 0.03 * swirl) * 0.9, 0.33 - tide)) * NEBULA_ORANGE;
    nebula = lerp(nebula, NEBULA_WHITE,
        smoothstep(0, 1, nebulaCloud((scaled + 0.021 * whiteSwirl) * 0.9, 0.25 + whiteTide)));

    // Not next to the moon.
    visibility *= 1 - pow8(abs(dot(direction, frame.sunDirection)));
    nebula.a *= min(pow4(nebula.a), 1);

    // It has stars of its own.
    static const float SCALE = 0.25 * STARS_PER_UNIT;
    float2 cell = floor(position * SCALE) / STARS_PER_UNIT;
    float width = spread * SCALE / (direction.y + 0.75 * length(direction.xz));
    nebula.rgb *= 1.5 + 10 * pow2(max(starNoise(cell) * starNoise(cell + 0.1) - 0.6, 0)) * starShare(width);

    // Measure the gas before it fades towards the horizon and the moon. A faint wisp gains little, and
    // the extra light levels off in the densest knots so their stars still stand out.
    float3 gas = max(nebula.rgb * nebula.a, 0);
    float brightness = luma(gas);
    float gain = NEBULA_GLOW * brightness / (pow2(NEBULA_MIDDLE) + pow2(brightness));
    return gas * (1 + gain) * visibility;
}

// Curtains of light high above the camera. `noise` hides the gaps between the steps, of which there are AURORA_STEPS or
// AURORA_STEPS_REFLECTED.
public float3 auroraBorealis(float3 direction, float noise, uint steps)
{
    if (!frame.has(Feature::Aurora) || frame.dimension != Dimension::Overworld)
        return 0;

    float visibility = easeOut(saturate(direction.y * 1.5 - 0.225), 2) - frame.sunVisibility - frame.rainFactor
        - blindnessOrDarkness();
    visibility = (visibility * (1 - direction.y * 0.9) - frame.moonPhase) * frame.inSnowy;
    if (visibility < MIN_VISIBILITY)
        return 0;

    float2 slope = direction.xz / direction.y;
    float2 drift = frame.cameraWorldPosition.xz * 0.0075 + float2(frame.nightSkySeconds * 0.04, 0);
    float flicker = frame.repetitions(4);
    // Skip nearby samples and shorten the far end of the march when using fewer steps.
    float lastStep = steps + (steps == AURORA_STEPS ? 5 : 10);
    float3 aurora = 0;
    for (uint i = 0; i < steps; i++)
    {
        float height = pow2((i + noise + 5) / lastStep);
        float2 position = (slope * (0.8 + height) * 11 + drift) * AURORA_NOISE_SCALE;
        float curtain = 1 - 2 * abs(sampleNoise(position).r - 0.5);
        curtain = pow2(pow8(curtain));
        curtain *= sampleNoise(position * 3 + flicker).b * sampleNoise(position * 5 - flicker).b;

        float lowness = 1 - height;
        aurora += curtain * lowness
            * lerp(float3(7.0, 2.2, 12.0), float3(6.0, 16.0, 12.0), pow4(lowness));
    }
    return nightHighlight(aurora * 1.8 * visibility / steps, 1);
}

// A rainbow's colors from its outside (0) to its inside (1).
float3 spectrum(float share)
{
    float3 hue = frac(share + float3(-0.55, 4.3, 2.2) / 6) * 6;
    return saturate(abs(hue - 3) - 1);
}

// To add to everything up to `distance` along a camera ray, far beyond the land in the sky. `translucentDistance` is 0
// without a surface that lets through `transmission`.
public float3 rainbow(float3 direction, float distance, float translucentDistance, float transmission, float noise)
{
    if (frame.rainbow <= MIN_VISIBILITY)
        return 0;

    float share = saturate(1 - (dot(direction, frame.lightDirection) - RAINBOW_EDGE) / RAINBOW_WIDTH);
    float reach = frame.renderDistanceBlocks * RAINBOW_DISTANCE;
    float visibility = pow4(share * (1 - share) * 3.7) * pow2(min(distance / reach, 1));
    visibility *= frame.rainbow * (1 - skyPalette.caveShare);
    if (visibility <= 0)
        return 0;

    float hue = smoothstep(0, 1, pow(share, 1.4 + max(share - 0.5, 0) * 1.6)) * 0.85 + (noise - 0.5) * 0.1;
    float3 color = (spectrum(hue) + spectrum(hue + 0.1) + spectrum(hue - 0.1)) / 3;
    color.r += pow2(max(share - 0.5, 0)) * (1 - share) * 26;
    color = pow(color, 2.2) * float3(0.25, 0.075, 0.25) * 3;

    if (translucentDistance > 0 && translucentDistance < reach)
        color *= lerp(transmission, 1, translucentDistance / reach);
    if (frame.cameraMedium != Medium::Air)
        color *= easeOut(max(direction.y, 0), 2);
    return color * visibility;
}
