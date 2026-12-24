// Lays rain and snow over the finished frames of the scene, adapted from Complementary Shaders. A streak of rain is
// somewhere else in every frame, so whatever averages frames has to come before this: it would take the streaks for
// noise. Vanilla supplies a column per block around the camera, and WeatherColumns clips them to roofs and leaves.
import air.air_layer;
import air.fog;
import air.weather;
import common.color;
import common.frame;
import common.math;
import geometry.ray_traversal;

static const int MAX_RADIUS = 10;
static const int MAX_COLUMNS = (2 * MAX_RADIUS + 1) * (2 * MAX_RADIUS + 1);

static const uint KIND_NONE = 0;
static const uint KIND_RAIN = 1;

// How often the pictures repeat per block of height.
static const float REPEATS_PER_BLOCK = 0.25;
// Complementary lets twice as many and thinner streaks of rain fall than vanilla.
static const float RAIN_REPEATS = 2;
static const float RAIN_OPACITY = 0.19;
static const float SNOW_OPACITY = 0.75;
// Rain bundles light, and more of the glow around lamps than snow does.
static const float RAIN_BRIGHTNESS = 1.33;
static const float RAIN_GLOW = 7;
// Closer than this, they fade away instead of growing into bars and large crosses.
static const float CLOSEST_BLOCKS = 0.5;
static const float CLOSE_BLOCKS = 3;
// Beside the camera and at the farthest columns.
static const float RAIN_NEAR_ALPHA = 1;
static const float SNOW_NEAR_ALPHA = 0.8;
static const float FAR_ALPHA = 0.5;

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
    // In columns.
    int radius;
    float intensity;
    // Into textures[].
    uint rainTexture;
    uint snowTexture;
    // (2 * radius + 1)^2 of them, row by row to the south. The middle one belongs to the block of the camera.
    Column columns[MAX_COLUMNS];
};

[[vk::binding(0, 1)]] Texture2D<float4> sceneImage;
// These three have the size that the frame was traced at.
[[vk::binding(1, 1)]] Texture2D<float> viewZImage;
[[vk::binding(2, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(3, 1)]] Texture2D<float> translucentMulImage;
// Bilinear, and only valid with one of the settings that light the air.
[[vk::binding(4, 1)]] Sampler2D<float4> lightFogImage;
[[vk::binding(5, 1)]] StructuredBuffer<Weather> columnsBuffer;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> pictureOutput;

// 16 bytes, written by WeatherPass.record.
struct Picture
{
    // Of sceneImage and pictureOutput.
    uint2 size;
    // How far off the middle of its pixels they show the scene, as UV.
    float2 offset;
};
[[vk::push_constant]] ConstantBuffer<Picture> picture;

// How opaque a texture is at `uv` for a pixel that covers `pixelUv` of it. Up close, texels stay squares with edges as
// wide as the pixel.
float filteredAlpha(Sampler2D<float4> texture, float2 uv, float2 pixelUv)
{
    float2 size;
    texture.GetDimensions(size.x, size.y);
    float2 texel = uv * size - 0.5;
    float2 corner = floor(texel);
    float2 share = saturate((texel - corner - 0.5) / clamp(pixelUv * size, 1e-3, 1) + 0.5);
    float4 alphas = texture.GatherAlpha((corner + 1) / size);
    return lerp(lerp(alphas.w, alphas.z, share.x), lerp(alphas.x, alphas.y, share.x), share.y);
}

// What falls along a camera ray over its first `reach` blocks, gamma-encoded. After `translucentDistance`, which is 0
// without a surface there, it is seen through that. `pixelWidth` is that of a pixel at distance 1, and `lightFog` the
// glow of the air.
AirLayer fallingAlong(float3 direction, float reach, float translucentDistance, float transmission, float pixelWidth,
                      float3 lightFog)
{
    AirLayer falling = AirLayer();
    int radius = columnsBuffer[0].radius;
    float endHeight = direction.y > 0 ? columnsBuffer[0].top : -(radius + 1);
    float steepness = max(abs(direction.y), 1e-4);
    reach = min(reach, abs(endHeight - frame.eye.y) / steepness);
    // Pictures stand upright, so a ray that goes up or down crosses more of their height within a pixel.
    float2 pixelBlocks = pixelWidth * float2(1, 1 / max(length(direction.xz), 0.05));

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
                float2 uv = float2(side + 0.5, -height * REPEATS_PER_BLOCK) + column.uv;
                float2 pixelUv = pixelBlocks * distance * float2(1, REPEATS_PER_BLOCK);
                float farness = min(dot(middle, middle) / pow2(float(radius)), 1);
                float3 light = fallingLight(1, (column.kindAndLight >> 8) / 15.0);
                float opacity = columnsBuffer[0].intensity * smoothstep(CLOSEST_BLOCKS, CLOSE_BLOCKS, distance)
                    * sightAt(distance);
                if (translucentDistance > 0 && distance > translucentDistance)
                    opacity *= transmission;

                // Apart, as hardware is slow to pick between two textures for each ray.
                if ((column.kindAndLight & 0xFF) == KIND_RAIN)
                {
                    float2 repeats = float2(RAIN_REPEATS, 1);
                    opacity *= filteredAlpha(textures[columnsBuffer[0].rainTexture], uv * repeats, pixelUv * repeats)
                        * lerp(RAIN_NEAR_ALPHA, FAR_ALPHA, farness) * RAIN_OPACITY;
                    falling.append(RAIN_TINT * light * RAIN_BRIGHTNESS + lightFog * RAIN_GLOW, opacity);
                }
                else
                {
                    opacity *= filteredAlpha(textures[columnsBuffer[0].snowTexture], uv, pixelUv)
                        * lerp(SNOW_NEAR_ALPHA, FAR_ALPHA, farness) * SNOW_OPACITY;
                    falling.append(light + lightFog, opacity);
                }
            }
        }

        entry = min(exits.x, exits.y);
        bool2 crossed = exits <= entry;
        cell += select(crossed, cellStep, 0);
        exits += select(crossed, exitStep, 0);
    }
    return falling;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= picture.size))
        return;

    float3 scene = sceneImage[pixel].rgb;
    pictureOutput[pixel] = float4(scene, 1);
    if (frame.cameraMedium == Medium::PowderSnow)
        return;

    float2 uv = (float2(pixel) + 0.5) / picture.size + picture.offset;
    float3 direction = rayThrough(uv);
    float pixelWidth = length(rayThrough(uv + float2(0, 1.0 / picture.size.y)) - direction);
    // The traced pixel whose ray went closest to this one.
    uint2 traced = frame.tracedPixel(pixelAt(uv - frame.jitter));
    float3 lightFog = frame.has(Feature::VolumetricLight | Feature::ColoredLightFog)
        ? shownLightFog(sqrt(lightFogImage.SampleLevel(uv, 0).rgb))
        : 0;
    AirLayer falling = fallingAlong(direction, rayDistance(direction, viewZImage[traced]),
        translucentAddImage[traced].a, translucentMulImage[traced], pixelWidth, lightFog);
    if (any(falling.transmittance < 1))
        pictureOutput[pixel] = float4(storableLight(gammaToLinear(falling.over(linearToGamma(scene)))), 1);
}
