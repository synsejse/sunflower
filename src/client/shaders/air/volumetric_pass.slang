// Adds up the light that the air in front of each surface scatters towards the camera or gives off, at half resolution:
// rays of sun and moon, the Nether's storm, the End's beams, and the glow around emissive blocks. What reaches the air
// is in air_grid.slang already, so this traces nothing.
//
// Volume shapes and color formulas adapted from Complementary Shaders.
import air.air_grid;
import air.air_layer;
import air.dimension_volumes;
import air.fog;
import common.color;
import common.frame;
import common.math;
import common.noise;
import common.noise_texture;
import geometry.ray_traversal;
import sky.atmosphere;
import translucency.water_glass;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
[[vk::binding(1, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(2, 1)]] Texture2D<float> translucentMulImage;
[[vk::binding(3, 1)]] Sampler3D<float4> airSunlight;
[[vk::binding(4, 1)]] Sampler3D<float4> airGlow;
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> volumetricsOutput;
[[vk::binding(6, 1)]] [[vk::image_format("r11f_g11f_b10f")]] RWTexture2D<float3> lightFogOutput;

static const float WATER_RANGE = 128;
static const float MAX_SHAFT_RANGE = 512;
static const float END_RANGE = 1536;
static const uint END_STEPS = 45;
static const uint END_FAR_STEPS = 15;
static const float END_EXPONENT = 1.3;
static const float END_FAR_EXPONENT = 2.5;
static const float END_CURVE = 0.55;
// Terrain that lets less than this through hides the beams behind it.
static const float END_MIN_SHARE = 0.01;
static const float GLOW_RANGE = 128;
// How many blocks of the world one unit of the smoke's noise spans, and its three octaves.
static const float SMOKE_SCALE = 0.0015;
static const uint SMOKE_OCTAVES = 3;
static const float SMOKE_FREQUENCIES[SMOKE_OCTAVES] = { 1, 3, 9 };
static const float SMOKE_WEIGHTS[SMOKE_OCTAVES] = { 0.65, 0.25, 0.10 };

// A pixel's camera ray and what it meets.
struct View
{
    float2 uv;
    float3 direction;
    // MAX_DISTANCE in the sky.
    float distance;
    // `distance` without a translucent surface.
    float translucentDistance;
    float transmission;

    // What the translucent surface lets through of the light between two distances, on average.
    float shareBetween(float start, float end)
    {
        return lerp(1, transmission, saturate((end - translucentDistance) / (end - start)));
    }
};

// How much light the air scatters along a ray.
struct Scattering
{
    // All air up to this distance counts as 1.
    float range;
    float curve;

    float upTo(float distance)
    {
        return smoothstep(0, 1, pow(min(distance / range, 1), curve));
    }
};

// How much of the light the smoke around a place leaves, for a stretch of a ray of that length with a single sample.
//
// The sample only tells of features that are as long as the stretch. Shorter ones it meets or misses by chance, and
// which of the two changes as the camera moves along the ray, so the smoke would flicker in flight. Their octaves
// count less, and as their mean from half the length on, which is what a long stretch through them adds up to.
float smoke(float3 position, float stretch)
{
    float3 coordinate = position * SMOKE_SCALE;
    float3 wind = frame.repetitions(4) * float3(0, 1, -2);
    float smoke = 0;
    for (uint octave = 0; octave < SMOKE_OCTAVES; octave++)
    {
        float frequency = SMOKE_FREQUENCIES[octave];
        float featureBlocks = NOISE_FEATURE_WIDTH / (SMOKE_SCALE * frequency);
        float share = saturate(2 - stretch / featureBlocks);
        float noise = MEAN_NOISE;
        if (share > 0)
            noise = lerp(noise, noise3D((coordinate + (octave == 1 ? -wind : wind)) * frequency), share);
        smoke += SMOKE_WEIGHTS[octave] * noise;
    }
    return smoothstep(0, 1, smoothstep(0, 1, smoothstep(0, 1, smoke)));
}

float3 airSunlightAt(float2 uv, float distance)
{
    float3 place = gridUv(uv, sliceAt(distance));
    float4 light = airSunlight.SampleLevel(place, 0);
    return filledShare(light.rgb, light.a);
}

// Light from a distance once it has come through the water to the camera, which gives it the color of water, but no
// more of it if it has come through much water before.
float3 tintedByWater(float3 light, float distance)
{
    float3 tint = frame.waterColor / max(max3(frame.waterColor.r, frame.waterColor.g, frame.waterColor.b), 1e-4);
    float3 most = max3(light.r, light.g, light.b) * waterTransmittance(WATER_TINT_BLOCKS, tint);
    return max(light * waterTransmittance(min(distance, WATER_TINT_BLOCKS), tint), min(light, most));
}

// Sun and moon along a camera ray.
float3 scatteredSunlight(View view, Scattering air)
{
    float end = min(view.distance, air.range);
    float smokePower = frame.has(Feature::LightshaftSmoke) ? pow2(1 - end / air.range) : 0;
    float gridEnd = min(end, GRID_RANGE);
    float3 light = 0;
    float start = 0;
    float startShare = 0;
    float smokeShare = 1;
    for (uint slice = 0; slice < SLICES && start < gridEnd; slice++)
    {
        float sliceEnd = min(sliceStart(slice + 1), gridEnd);
        float middle = 0.5 * (start + sliceEnd);
        if (smokePower > 0)
            smokeShare = pow(smoke(worldPosition(view.direction, middle), sliceEnd - start), smokePower);

        float endShare = air.upTo(sliceEnd);
        float3 sunlight = airSunlightAt(view.uv, middle) * ((endShare - startShare) * smokeShare);
        if (frame.cameraMedium == Medium::Water)
            sunlight = tintedByWater(sunlight, middle);
        light += sunlight * view.shareBetween(start, sliceEnd) * (1 - bossFogOpacity(middle));
        start = sliceEnd;
        startShare = endShare;
    }
    if (end <= GRID_RANGE || frame.bossFog != 0)
        return light;

    // Nothing is known about what shades the rest.
    float rest = frame.cameraSkyLight * (air.upTo(end) - startShare);
    if (smokePower > 0)
        rest *= pow(smoke(worldPosition(view.direction, 0.5 * (GRID_RANGE + end)), end - GRID_RANGE), smokePower);
    return light + rest * view.shareBetween(GRID_RANGE, end);
}

// Under water, sun and moon along the rest of a camera ray that the surface sends back down. Without it, all that is
// above the horizon would be a lot darker than what is below. The grid has the light at the places that the ray gets to,
// as they lie before the camera too, only lower, and none where the ground is in front of them. Glass counts as the
// surface as well.
float3 mirroredSunlight(View view, Scattering air)
{
    float surface = view.translucentDistance;
    float end = min(air.range, GRID_RANGE);
    float share = reflectanceOf(float3(0, 1, 0), view.direction, true);
    float3 light = 0;
    float start = surface;
    float startShare = air.upTo(start);
    for (uint slice = uint(sliceAt(surface)); slice < SLICES && start < end; slice++)
    {
        float sliceEnd = min(sliceStart(slice + 1), end);
        float middle = 0.5 * (start + sliceEnd);
        float3 place = view.direction * float3(middle, 2 * surface - middle, middle);
        float4 clip = mul(frame.worldToClip, float4(frame.eye + place, 1));
        // Behind the camera, for whoever looks up.
        if (clip.w <= 0)
            break;

        float endShare = air.upTo(sliceEnd);
        float3 sunlight = airSunlightAt(saturate(clipUv(clip)), length(place));
        light += tintedByWater(sunlight, middle) * (endShare - startShare);
        start = sliceEnd;
        startShare = endShare;
    }
    return light * share;
}

// Light of the sun or the moon that the Overworld's air scatters on its way past the camera.
float3 lightshafts(View view)
{
    bool underwater = frame.cameraMedium == Medium::Water;
    bool isDay = frame.sunVisibility >= 0.5;
    float rain = pow2(frame.rainFactor);
    float lowSun = pow2(1 - frame.noonFactor);
    // The light is spread over all of the range. Over that of distant terrain, nothing would be left of the shafts
    // between the nearest trees.
    float far = min(frame.renderDistanceBlocks, MAX_SHAFT_RANGE);
    float3 color = shaftColor();
    float strength = 1 - blindnessOrDarkness();

    // How strongly the surroundings ask for shafts. They always do under water and in sandstorms.
    float sense = underwater ? 1 : lerp(frame.lightshaftSense, 1, frame.inDry * frame.rainFactor);
    if (!isDay)
    {
        sense = 0;
        float night = 0.3 + 0.4 * rain + 0.5 * max(far - view.distance, 0) / far;
        strength *= lerp(night, 1, frame.inPaleGarden);
        color = normalize(pow(color, 1 - max(1 - 1.5 * frame.nightFactor, 0) + frame.rainFactor));
        color *= 0.0766 + 0.0766 * frame.screenBrightness;
    }
    sense = lerp(sense, 1, frame.inPaleGarden);
    strength *= 1 + 3 * frame.inPaleGarden * (1 - frame.sunVisibility);

    // Looking along the rays shows them best, and the sky overhead hardly at all.
    float rainyNight = (1 - frame.sunVisibility) * frame.rainFactor;
    // The moon is opposite to the sun. Lightning may be where frame.lightDirection points.
    float towardsLight = 0.5 + 0.5 * dot(view.direction, isDay ? frame.sunDirection : -frame.sunDirection);
    float lowness = lerp(pow2(1 - max(view.direction.y, 0)), 1, 0.5 * sense);
    lowness = pow(smoothstep(0, 1, lowness), min(view.distance / far, 1) * (3 - 2 * sense));
    strength *= lerp(lowness * towardsLight, 1, 0.4 * rainyNight);
    strength *= min(abs(frame.sunDirection.y) - 0.05, 0.15) / 0.15;
    strength *= lerp(lowSun * 0.875 + 0.125, 1, max(sense, rain)) * (1.4 - 0.4 * frame.rainFactor);
    if (strength < 1e-4)
        return 0;

    Scattering air;
    air.range = underwater ? WATER_RANGE : max(far * 0.98, WATER_RANGE);
    air.curve = lerp(0.9, 0.5, max(sense, frame.rainFactor));
    float3 light = scatteredSunlight(view, air);
    if (underwater && view.direction.y > 0 && view.translucentDistance < min(view.distance, air.range))
        light += mirroredSunlight(view, air);

    color = pow(color, 0.5 + (0.5 + 0.25 * frame.sunVisibility) * (1 - frame.noonFactor) * (1 - frame.rainFactor)
        + 0.3 * frame.rainFactor);
    color *= 1 - (0.3 + 0.3 * frame.noonFactor) * frame.rainFactor - 0.5 * rainyNight
        + frame.sunVisibility * lowSun * (1 - frame.rainFactor);
    light *= color;
    float3 sulfurous = luma(light) * float3(1, 1, 1 - 0.5 * frame.inSulfurCaves);
    return lerp(light, sulfurous, frame.inSulfurCaves) * strength;
}

// The End's beams stand all the way to the horizon, so whatever is about to vanish there lets them through.
float3 beamsOfTheEnd(View view, float jitter)
{
    bool fades = frame.has(Feature::Fog);
    float shareBehind = fades ? borderOpacity(view.direction * view.distance) : 0;
    float layerFade = fades ? borderOpacity(view.direction * view.translucentDistance) : 0;
    float shareBehindLayer = lerp(view.transmission, 1, layerFade);
    float nearRange = min(frame.renderDistanceBlocks * 0.98, GRID_RANGE);
    Scattering air = { END_RANGE, END_CURVE };

    float3 light = 0;
    float lastShare = 0;
    for (uint i = 0; i <= END_STEPS + END_FAR_STEPS; i++)
    {
        bool isNear = i <= END_STEPS;
        float distance = isNear
            ? pow((i + jitter) / END_STEPS, END_EXPONENT) * nearRange
            : lerp(nearRange, END_RANGE, pow((i - END_STEPS + jitter) / END_FAR_STEPS, END_FAR_EXPONENT));
        float visibility = 1 - bossFogOpacity(distance);
        bool isBehind = distance >= view.distance;
        if (visibility == 0 || isBehind && shareBehind < END_MIN_SHARE)
            break;

        float share = air.upTo(distance);
        float3 density = share - lastShare;
        lastShare = share;
        // The grid is empty behind what the camera sees, so nothing is known about what shades the rest.
        if (isBehind)
            density *= shareBehind;
        else if (isNear)
            density *= airSunlightAt(view.uv, min(distance, GRID_RANGE));
        if (all(density <= 0))
            continue;

        if (distance > view.translucentDistance)
            density *= shareBehindLayer;
        light += density * endBeams(view.direction, distance) * visibility;
    }
    return light * (1 - blindnessOrDarkness());
}

// The colored glow of the air around emissive blocks, on average along GLOW_RANGE.
float3 coloredLightFog(View view)
{
    float range = min(GLOW_RANGE, frame.renderDistanceBlocks);
    float end = min(view.distance, range);
    float3 glow = 0;
    float start = 0;
    for (uint slice = 0; slice < SLICES && start < end; slice++)
    {
        float sliceEnd = min(sliceStart(slice + 1), end);
        float middle = 0.5 * (start + sliceEnd);
        float nearness = max(1 - middle * length(view.direction * float3(1, 2, 1)) / range, 0);
        float weight = (sliceEnd - start) * nearness;
        float4 light = airGlow.SampleLevel(gridUv(view.uv, sliceAt(middle)), 0);
        weight *= 1 - bossFogOpacity(middle);
        glow += filledShare(light.rgb, light.a) * view.shareBetween(start, sliceEnd) * weight;
        start = sliceEnd;
    }
    if (frame.dimension == Dimension::Nether)
        glow *= frame.biomeColor * 5;
    return glow * (1 - blindnessOrDarkness()) / range;
}

// Lava, powder snow and the fluids of mods hide everything beyond a few blocks.
bool seesAir()
{
    return frame.cameraMedium == Medium::Air || frame.cameraMedium == Medium::Water;
}

// Lightshafts or beams, linear, or the storm.
AirLayer volumetrics(View view, float jitter)
{
    if (!frame.has(Feature::VolumetricLight) || !seesAir())
        return AirLayer();

    switch (frame.dimension)
    {
    case Dimension::Nether:
        return netherStorm(view.direction, view.distance, view.translucentDistance, view.transmission, jitter);
    case Dimension::End:
        return AirLayer(beamsOfTheEnd(view, jitter) * frame.volumetricIntensity, 1);
    default:
        return AirLayer(lightshafts(view) * frame.volumetricIntensity, 1);
    }
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    uint2 pixel = texel * VOLUMETRIC_DIVISOR;
    if (any(pixel >= frame.size))
        return;

    View view;
    view.uv = pixelUv(pixel);
    view.direction = cameraRay(pixel);
    float viewZ = viewZImage[pixel];
    view.distance = viewZ == SKY_VIEW_Z ? MAX_DISTANCE : rayDistance(view.direction, viewZ);
    float translucentDistance = translucentAddImage[pixel].a;
    view.translucentDistance = translucentDistance > 0 ? translucentDistance : view.distance;
    view.transmission = translucentMulImage[pixel];

    AirLayer air = volumetrics(view, spatiotemporalNoise(texel, frame.frameIndex).x);
    volumetricsOutput[texel] = max(float4(air.light, air.transmittance.x), 0);

    bool hasLightFog = frame.has(Feature::ColoredLightFog) && seesAir();
    // The square of how bright it looks. The fourth power of faint light is too small for the format, so each color
    // would end at an edge of its own.
    lightFogOutput[texel] = hasLightFog ? sqrt(max(coloredLightFog(view), 0)) : 0;
}
