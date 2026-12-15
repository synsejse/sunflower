// The Overworld's clouds: a layer of noise that camera rays and reflections march through. Shapes and colors are those
// of Complementary Unbound at its High profile, so the odd constants are its own.
module clouds;
import atmosphere;
import color;
import frame;
import noise_texture;
import sky;

// Size of the noise in the world, in repetitions per block. Atmosphere.CLOUD_PERIOD is a multiple of its period.
static const float NOISE_SCALE = 0.00012;
static const uint OCTAVES = 4;
// In repetitions of the noise per second. Atmosphere.CLOUD_PERIOD_TICKS is a multiple of every octave's period.
static const float WIND_SPEED = 0.0006;
static const float BASE_AMOUNT = 0.8;
// How much more of them there is when seen from above, and in rain.
static const float ABOVE_AMOUNT = 0.1;
static const float RAIN_AMOUNT = 0.4;
// Horizontal blocks to where the last clouds have faded away.
static const float MAX_RANGE = 4000;
// Less than this is no cloud at all.
static const float MIN_DENSITY = 1e-5;
// Keeps rays from running along the layer forever.
static const float MIN_SLOPE = 1e-5;

// Complementary Shaders takes a single march per pixel and has its TAA average the noise of successive frames. Several
// marches at once do instead. The fewer steps each one takes, the noisier and cheaper it is, so that all pixels get about
// SAMPLES in total.
static const float SAMPLES = 24;
static const uint MIN_MARCHES = 2;
static const uint MAX_MARCHES = 8;

static const float SHADOW_NOISE_SCALE = 0.0002;
static const float SHADOW_BLOCKS_PER_SECOND = 4;
static const float SHADOW_BLUR = 0.002;
static const float2 SHADOW_OFFSETS[8] = {
    float2(0, 1), float2(0.7071, 0.7071), float2(1, 0), float2(0.7071, -0.7071),
    float2(0, -1), float2(-0.7071, -0.7071), float2(-1, 0), float2(-0.7071, 0.7071)
};

// How precisely a ray sees the clouds. Opacity grows with each step through them, so none of it can change on its own.
struct Detail
{
    // Half the height of the layer.
    float halfHeight;
    float stepBlocks;
    float amount;
};

static const Detail CAMERA_DETAIL = { 16, 32, 1.14 };
// Complementary Shaders' own for reflections, for half the steps.
static const Detail REFLECTION_DETAIL = { 11, 64, 1.14 * 1.2 };

// The colors of a whole ray's clouds, gamma-encoded.
struct Palette
{
    float3 ambient;
    float3 light;
    float3 sky;
};

// The clouds along a ray, gamma-encoded like the picture that they cover.
public struct Clouds
{
    // What they add themselves.
    public float3 light;
    // The share of what is behind that comes through.
    public float transmittance;
    // To the first of them, infinite without any.
    public float distance;
};

static const Clouds NO_CLOUDS = { 0, 1, 1e30 };

// At a position relative to the camera. `height` is the position's real one and `depth` how far it lies below the eye.
// Nothing is there unless the result is positive.
float cloudDensity(Detail detail, float3 position, float height, float depth)
{
    float3 coordinate = float3(position.x + frame.cloudOrigin.x, height, position.z + frame.cloudOrigin.y) * NOISE_SCALE;
    float wind = frame.cloudSeconds * WIND_SPEED;
    float noise = 0;
    float weight = 1;
    float weightSum = 0;
    for (uint octave = 0; octave < OCTAVES; octave++)
    {
        noise += noise3D(coordinate - float3(0, 0, wind)) * weight;
        weightSum += weight;
        coordinate *= 3;
        wind *= 0.5;
        weight *= 0.5;
    }
    noise = squared(noise / weightSum);
    noise *= detail.amount * (BASE_AMOUNT + ABOVE_AMOUNT * saturate(depth / (2 * detail.halfHeight))
        + RAIN_AMOUNT * frame.rainFactor);

    // Clouds only taper off right at the top and the bottom of the layer, which makes them look puffy.
    float edge = clamp(abs(frame.cloudAltitude - height) / detail.halfHeight, 0.001, 0.999);
    return noise - (pow(edge, 8) * 0.2 + 0.25);
}

Palette cloudPalette(float3 direction)
{
    SkyGradient day = daySky();
    float3 rain = lerp(nightSky().middle, day.middle * 0.875 + 0.375 * day.up, frame.sunFactor);
    float daylight = squared(frame.sunVisibility);

    Palette palette;
    palette.ambient = lerp(
        ambientColor() * (daylight * (0.55 + float3(0.2, 0.1, 0) * frame.noonFactor) + 0.35), rain * 0.5,
        frame.rainFactor);
    palette.light = lerp(
        cloudSunColor() * (1.3 + float3(0.1, -0.1, -0.3) * frame.noonFactor), rain * 0.45,
        frame.noonFactor * frame.rainFactor);
    palette.sky = skyGamma(direction, false);
    return palette;
}

// `origin` is relative to the camera. `surfaceDistance` is where something hides the clouds behind it, unless that has
// vanished in the sky by at least 0.7 of `skyShare`, 1 being the sky itself. `noise` from 0 to 1.
Clouds marchClouds(Detail detail, uint maxMarches, float3 origin, float3 direction, float surfaceDistance,
                   float skyShare, float noise)
{
    float slope = abs(direction.y) < MIN_SLOPE ? MIN_SLOPE : direction.y;
    float originHeight = frame.cameraWorldPosition.y + origin.y;
    float bottom = frame.cloudAltitude - detail.halfHeight;
    float toBottom = (bottom - originHeight) / slope;
    float toTop = (bottom + 2 * detail.halfHeight - originHeight) / slope;
    float start = max(min(toBottom, toTop), 0);
    float end = min(max(toBottom, toTop), MAX_RANGE / max(length(direction.xz), MIN_SLOPE));
    bool isHidden = skyShare < 0.7;
    if (end <= start || isHidden && start >= surfaceDistance)
        return NO_CLOUDS;

    Palette palette = cloudPalette(direction);
    float beyondSurface = squared(skyShare * 3.333333 - 2.333333);
    // From above and in rain they keep more of their color at a distance.
    float aboveClouds = saturate((originHeight - bottom) * 0.01);
    float skyFade = lerp(skyShare, 1, 0.4 * max(aboveClouds, rainFactorSquared()));
    float shade = 1 - 0.2 * (1 - skyFade) * max(squared(frame.sunVisibility), frame.nightFactor);
    float sight = squared(1 - blindnessOrDarkness());

    // Clouds are brightest and thinnest around the sun or the moon.
    float cosSun = dot(direction, frame.sunDirection);
    float towardsLight = max(frame.sunVisibility > 0.5 ? cosSun : -cosSun, 0);
    float clearTowardsLight = towardsLight * (1 - frame.rainFactor);
    float silverLining = squared(towardsLight) * abs(frame.sunVisibility - 0.5) * 2 * (2.5 + frame.rainFactor)
        + 1.5 * frame.rainFactor;
    float glare = pow(clearTowardsLight, 100) * frame.sunVisibility;
    float thinning = 0.5 + 10 * pow(clearTowardsLight, 90);

    float3 stride = direction * detail.stepBlocks;
    float steps = (end - start) / detail.stepBlocks;
    uint marches = min(clamp(uint(SAMPLES / (steps + 1)), MIN_MARCHES, MAX_MARCHES), maxMarches);
    float3 lightSum = 0;
    float opacitySum = 0;
    float firstHit = NO_CLOUDS.distance;
    for (uint march = 0; march < marches; march++)
    {
        float jitter = frac(noise + float(march) / marches);
        uint stepCount = uint(steps + jitter + 1);
        // Only the height starts at the edge of the layer; the rest is a step ahead, as in Complementary Shaders.
        float3 offset = direction * start + stride * jitter + float3(stride.x, 0, stride.z);
        float3 color = 0;
        float opacity = 0;
        for (uint i = 0; i < stepCount; i++, offset += stride)
        {
            float height = originHeight + offset.y;
            float horizontal = length(offset.xz);
            if (abs(height - frame.cloudAltitude) > detail.halfHeight || horizontal > MAX_RANGE)
                break;

            float distance = length(offset);
            bool isBeyond = distance > surfaceDistance;
            if (isBeyond && isHidden)
                break;

            float density = cloudDensity(detail, origin + offset, height, -offset.y);
            if (density <= MIN_DENSITY)
                continue;

            firstHit = min(firstHit, distance);
            float thickness = min(density * 8, 1);
            float lit = (height - bottom) / (2 * detail.halfHeight);
            lit *= 1 + 0.2 * silverLining * (1 - thickness) + glare;
            float3 sampleColor = (palette.ambient * (0.4 + 0.6 * lit) + palette.light * lit) * shade;

            // Into the sky with distance.
            float nearness = 1 - horizontal / MAX_RANGE;
            float clearness = squared(nearness * easeOut(nearness, 2)) * 0.69;
            sampleColor = lerp(palette.sky, sampleColor, lerp(1, clearness, skyFade) * 0.69) * sight;

            color = lerp(color, sampleColor, 1 - opacity);
            opacity += thickness * pow(min(nearness, 0.8) * 1.25, thinning) * (isBeyond ? beyondSurface : 1);
            if (opacity > 0.9)
            {
                opacity = 1;
                break;
            }
        }
        lightSum += color * opacity;
        opacitySum += opacity;
    }

    // Underground, the sky is only where chunks are missing.
    float visibility = (0.5 + 0.5 * skyFade) * (1 - caveFactor()) / marches;
    return { lightSum * visibility, 1 - opacitySum * visibility, firstHit };
}

// The clouds along a camera ray, of which a surface hides those behind it. `skyShare` is how much the surface has
// vanished in the sky, 1 for the sky itself. `noise` from 0 to 1, spread evenly over neighbouring pixels.
public Clouds evaluateClouds(float3 direction, float surfaceDistance, float skyShare, float noise)
{
    if (frame.clouds == 0)
        return NO_CLOUDS;
    return marchClouds(CAMERA_DETAIL, MAX_MARCHES, frame.eye, direction, surfaceDistance - 1, skyShare, noise);
}

// Puts clouds in front of the sky that a ray from `position` has found, both linear. In a single march, as reflections
// are noisy anyway.
public float3 evaluateCloudsForReflection(float3 sky, float3 position, float3 direction, float noise)
{
    if (frame.clouds == 0)
        return sky;

    Clouds clouds = marchClouds(REFLECTION_DETAIL, 1, position, direction, NO_CLOUDS.distance, 1, noise);
    return gammaToLinear(linearToGamma(sky) * clouds.transmittance + clouds.light);
}

// How much light of the sun or the moon reaches a position relative to the camera. As in Complementary Shaders, these
// shadows drift with the wind but don't belong to the clouds in the sky.
public float cloudShadow(float3 position)
{
    if (frame.cloudShadows == 0)
        return 1;

    float2 coordinate = position.xz + frame.cloudOrigin + (frame.cameraWorldPosition.y + position.y) * 0.25;
    coordinate.y -= SHADOW_BLOCKS_PER_SECOND * frame.cloudSeconds;
    coordinate *= SHADOW_NOISE_SCALE;

    float sum = 0;
    for (uint i = 0; i < 8; i++)
        sum += sampleNoise(coordinate + SHADOW_BLUR * SHADOW_OFFSETS[i]).b;
    return smoothstep(0, 1, squared(min(sum * 0.2, 1)));
}
