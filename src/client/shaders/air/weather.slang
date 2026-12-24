// Rain and snow adapted from Complementary Shaders. Vanilla supplies a column per block around the camera.
// WeatherColumns clips them to roofs and leaves. Each camera ray finds the first column with a drop in its way.
module weather;
import common.frame;
import common.math;
import geometry.ray_traversal;
import geometry.terrain;
import sky.atmosphere;

static const int MAX_RADIUS = 10;
static const int MAX_COLUMNS = (2 * MAX_RADIUS + 1) * (2 * MAX_RADIUS + 1);

static const uint KIND_NONE = 0;
static const uint KIND_RAIN = 1;

// How often the pictures repeat per block of height.
static const float REPEATS_PER_BLOCK = 0.25;
// Complementary lets twice as many and thinner streaks of rain fall than vanilla.
static const float RAIN_REPEATS = 2;
// Less is cut off.
static const float MIN_ALPHA = 0.1;
static const float RAIN_OPACITY = 0.25;
static const float SNOW_OPACITY = 0.75;
// Of splashes and drips. They are only a texel or two wide, so with as little as rain they would hardly show.
static const float DROP_OPACITY = 0.4;
// How much of a flash of lightning shows on what falls.
static const float LIGHTNING_ON_DROPS = 0.8;
// Beside the camera and at the farthest columns.
static const float RAIN_NEAR_ALPHA = 1;
static const float SNOW_NEAR_ALPHA = 0.8;
static const float FAR_ALPHA = 0.5;

static const float3 RAIN_TINT = float3(0.925, 0.96, 1.0);
static const float3 BLOCK_LIGHT = float3(0.1775, 0.104, 0.077);

// 16 bytes. WeatherColumns writes this and Weather, whose constants and layouts belong together with these.
struct Column
{
    // What to add to the picture's coordinates at the height of the camera. First, as it has to start at a multiple of
    // 8.
    float2 uv;
    // Relative to the camera.
    float bottom;
    // One of KIND_*, or snow, and from bit 8 on the block light, 0 to 15.
    uint kindAndLight;
};

// 48 bytes before the columns.
struct Weather
{
    // Of the camera within its block.
    float2 cameraOffset;
    // Wind moves a point of a column by shift + lean * height, and pushes it closer by the share taper * height.
    float2 shift;
    float2 lean;
    float taper;
    // Where all columns begin, relative to the camera.
    float top;
    // In columns, 0 without rain and snow.
    int radius;
    float intensity;
    // Into textures[].
    uint rainTexture;
    uint snowTexture;
    // (2 * radius + 1)^2 of them, row by row to the south. The middle one belongs to the block of the camera.
    Column columns[MAX_COLUMNS];
};

[[vk::binding(21, 1)]] StructuredBuffer<Weather> columnsBuffer;

// Something that falls. Without `opacity` there is nothing.
struct Drop
{
    float distance;
    float opacity;
    bool isRain;
    float blockLight;
};

// How much of a camera ray at a point of a column's picture is covered.
float dropAlpha(Column column, float2 uv, float2 middle)
{
    bool isRain = (column.kindAndLight & 0xFF) == KIND_RAIN;
    uint slot = isRain ? columnsBuffer[0].rainTexture : columnsBuffer[0].snowTexture;
    uv.x *= isRain ? RAIN_REPEATS : 1;

    float farness = min(dot(middle, middle) / pow2(float(columnsBuffer[0].radius)), 1);
    float alpha = lerp(isRain ? RAIN_NEAR_ALPHA : SNOW_NEAR_ALPHA, FAR_ALPHA, farness) * columnsBuffer[0].intensity;
    return textures[NonUniformResourceIndex(slot)].SampleLevel(uv, 0).a * alpha;
}

// The first drop or flake on a camera ray that is closer than `reach`.
Drop nearestDrop(float3 direction, float reach)
{
    Drop drop = { 0, 0, false, 0 };
    int radius = columnsBuffer[0].radius;
    if (radius <= 0)
        return drop;

    float endHeight = direction.y > 0 ? columnsBuffer[0].top : -(radius + 1);
    float steepness = max(abs(direction.y), 1e-4);
    reach = min(reach, abs(endHeight - frame.eye.y) / steepness);

    // Straightens the columns. Their lean and taper turn a straight ray into another one, which makes the same progress
    // only when measured as `progress = distance / (scale + distance * scaleSlope)`.
    float2 lean = columnsBuffer[0].lean;
    float taper = columnsBuffer[0].taper;
    float scale = 1 - taper * frame.eye.y;
    float scaleSlope = -taper * direction.y;
    float2 start = (frame.eye.xz - columnsBuffer[0].shift - lean * frame.eye.y) / scale;
    float2 slope = direction.xz - lean * direction.y - start * scaleSlope;
    slope = select(abs(slope) < 1e-5, 1e-5, slope);
    float end = reach / (scale + reach * scaleSlope);

    // A picture is one block wide and turned around the middle of its block, so it never reaches out of it. Going from
    // block to block therefore finds them from near to far.
    float2 cameraOffset = columnsBuffer[0].cameraOffset;
    int2 cell = int2(floor(start + cameraOffset));
    int2 cellStep = select(slope > 0, int2(1), int2(-1));
    float2 exits = (cell + select(slope > 0, 1.0, 0.0) - cameraOffset - start) / slope;
    float2 exitStep = abs(1 / slope);
    float entry = 0;
    while (entry < end && all(abs(cell) <= radius))
    {
        Column column = columnsBuffer[0].columns[(cell.y + radius) * (2 * radius + 1) + cell.x + radius];
        // Vanilla has no picture around the camera itself either, as it couldn't face it.
        if (column.kindAndLight != KIND_NONE && any(cell != 0))
        {
            float2 normal = normalize(float2(cell));
            float2 middle = cell + 0.5 - cameraOffset;
            float progress = dot(middle - start, normal) / dot(slope, normal);
            float side = dot(start + progress * slope - middle, float2(-normal.y, normal.x));
            float distance = progress * scale / (1 - progress * scaleSlope);
            float height = frame.eye.y + distance * direction.y;
            if (progress > 0 && progress < end && abs(side) <= 0.5 && height >= column.bottom
                && height <= columnsBuffer[0].top)
            {
                float alpha = dropAlpha(column, column.uv + float2(side + 0.5, -height * REPEATS_PER_BLOCK), middle);
                if (alpha >= MIN_ALPHA)
                {
                    drop.distance = distance;
                    drop.isRain = (column.kindAndLight & 0xFF) == KIND_RAIN;
                    drop.opacity = alpha * (drop.isRain ? RAIN_OPACITY : SNOW_OPACITY);
                    drop.blockLight = (column.kindAndLight >> 8) / 15.0;
                    return drop;
                }
            }
        }

        entry = min(exits.x, exits.y);
        bool2 crossed = exits <= entry;
        cell += select(crossed, cellStep, 0);
        exits += select(crossed, exitStep, 0);
    }
    return drop;
}

// The light on something that falls, gamma-encoded.
float3 fallingLight(float skyLight, float blockLight)
{
    return BLOCK_LIGHT * 2 * blockLight
        + (skyPalette.ambient + 0.2 * skyPalette.lightshaft) * (0.6 + 0.3 * frame.sunFactor) * skyLight
        + LIGHTNING_COLOR * (LIGHTNING_ON_DROPS * frame.lightningLight * skyLight);
}

// The color and opacity of a drop that vanilla draws as a particle, gamma-encoded and with its light.
public float4 waterDrop(Surface surface, float alpha)
{
    return float4(RAIN_TINT * fallingLight(surface.skyLight, surface.blockLight), DROP_OPACITY * alpha);
}

// Lays rain and snow over the gamma-encoded `color` of a camera ray that ends after `distance`. `translucentDistance`
// is 0 without a surface that lets through `transmission`. `lightFog` is the glow of the air that `color` already has.
public float3 throughWeather(float3 color, float3 direction, float distance, float translucentDistance,
                             float transmission, float3 lightFog)
{
    Drop drop = nearestDrop(direction, distance);
    if (drop.opacity <= 0 || frame.cameraMedium == Medium::PowderSnow)
        return color;

    float3 light = fallingLight(1, drop.blockLight);
    // Rain also shows some of what is behind it and catches more of the glow around lights.
    float3 dropColor = drop.isRain
        ? RAIN_TINT * light + lightFog * 9 + color * 0.25
        : light + lightFog;

    bool isBehind = translucentDistance > 0 && drop.distance > translucentDistance;
    return lerp(color, dropColor, drop.opacity * (isBehind ? transmission : 1));
}
