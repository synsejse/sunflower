// The Overworld's clouds: a layer of noise that camera rays and reflections march through. Shapes and colors are those
// of Complementary Unbound at its High profile, so the odd constants are its own.
module clouds;
import air.air_layer;
import common.frame;
import common.math;
import common.noise_texture;
import sky.atmosphere;
import sky.sky;

// Size of the noise in the world, in repetitions per block. Atmosphere.CLOUD_PERIOD is a multiple of its period.
static const float NOISE_SCALE = 0.00012;
static const uint OCTAVES = 4;
// In repetitions of the noise per second. Atmosphere.CLOUD_PERIOD_TICKS is a multiple of every octave's period.
static const float WIND_SPEED = 0.0006;
// How fast that moves the largest octave, which is most of what there is to see, along the z axis.
public static const float CLOUD_BLOCKS_PER_SECOND = WIND_SPEED / NOISE_SCALE;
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

// Where camera_clouds_pass.slang has no marches of earlier frames to average, several at once do instead. The fewer
// steps each one takes, the noisier and cheaper it is, so that all pixels get about SAMPLES in total.
static const float SAMPLES = 24;
static const uint MIN_MARCHES = 2;
public static const uint MAX_MARCHES = 8;

// The share of the sun's or the moon's light that the thickest cloud keeps off the ground. Some always gets through.
static const float SHADOW_STRENGTH = 0.7;
// How high the light has to stand for its shadows, as the sine of its height above the horizon: none below the first
// and all of them from the second on. Lower than that it comes through clouds that are thousands of blocks away, which
// a flat layer tells nothing about.
static const float SHADOW_MIN_SLOPE = 0.1;
static const float SHADOW_FULL_SLOPE = 0.3;
// A step of a march counts a cloud as opaque from this density on.
static const float THICK_DENSITY = 0.125;
// Shadows leave out the finer octaves. Light that has come through a whole cloud shows none of what is a few blocks
// wide in it, and a single point of the noise would put that on the ground as blotches.
static const uint SHADOW_OCTAVES = 2;

// Of camera rays.
public static const float CLOUD_STEP_BLOCKS = 32;

// How precisely a ray sees the clouds. Opacity grows with each step through them, so none of it can change on its own.
struct Detail
{
    // Half the height of the layer.
    float halfHeight;
    float stepBlocks;
    float amount;
};

static const Detail CAMERA_DETAIL = { 16, CLOUD_STEP_BLOCKS, 1.14 };
// Complementary Shaders' own for reflections, for half the steps.
static const Detail REFLECTION_DETAIL = { 11, 64, 1.14 * 1.2 };

// How much of the aurora behind clouds they glow with themselves.
static const float AURORA_SHARE = 0.1;

static const float NO_CLOUDS_DISTANCE = 1e30;

// The clouds along a ray.
public struct CloudLayer
{
    public AirLayer air;
    // To the first of them, infinite without any.
    public float distance;

    public static CloudLayer none()
    {
        return { AirLayer(), NO_CLOUDS_DISTANCE };
    }

    // Comes after the marches, as it may start and end at once.
    [mutating]
    public void applyBlindness()
    {
        air.light *= pow2(1 - blindnessOrDarkness());
    }

    // Glows with what the sky behind shows of the aurora.
    [mutating]
    public void addAurora(float3 aurora)
    {
        air.light += aurora * AURORA_SHARE * (1 - air.transmittance);
    }
};

public bool isCloudDistance(float distance)
{
    return distance < NO_CLOUDS_DISTANCE;
}

// A ray that looks for clouds. `origin` is relative to the camera. `surfaceDistance` is where something hides the
// clouds behind it, unless that has vanished in the sky by at least 0.7 of `skyShare`, 1 being the sky itself.
public struct CloudRay
{
    public float3 origin;
    public float3 direction;
    public float surfaceDistance;
    public float skyShare;

    bool isHidden()
    {
        return skyShare < 0.7;
    }
};

// The part of a ray that lies in the layer of clouds, in blocks along it.
public struct CloudSpan
{
    public float start;
    public float end;
    public float stepBlocks;

    // Also if a surface hides all of it.
    public bool isEmpty()
    {
        return end <= start;
    }

    // Not always whole.
    float steps()
    {
        return (end - start) / stepBlocks;
    }

    // How many of them give a smooth picture within a single frame.
    public uint marches()
    {
        return clamp(uint(SAMPLES / (steps() + 1)), MIN_MARCHES, MAX_MARCHES);
    }
};

// At a position relative to the camera. `height` is the position's real one and `depth` how far it lies below the eye.
// Nothing is there unless the result is positive.
float cloudDensity(Detail detail, float3 position, float height, float depth, uint octaves = OCTAVES)
{
    float2 origin = frame.cloudOrigin;
    float3 coordinate = float3(position.x + origin.x, height, position.z + origin.y) * NOISE_SCALE;
    float wind = frame.cloudSeconds * WIND_SPEED;
    float noise = 0;
    float weight = 1;
    float weightSum = 0;
    for (uint octave = 0; octave < octaves; octave++)
    {
        noise += noise3D(coordinate - float3(0, 0, wind)) * weight;
        weightSum += weight;
        coordinate *= 3;
        wind *= 0.5;
        weight *= 0.5;
    }
    noise = pow2(noise / weightSum);
    noise *= detail.amount * (BASE_AMOUNT + ABOVE_AMOUNT * saturate(depth / (2 * detail.halfHeight))
        + RAIN_AMOUNT * frame.rainFactor);

    // Clouds only taper off right at the top and the bottom of the layer, which makes them look puffy.
    float edge = clamp(abs(frame.cloudAltitude - height) / detail.halfHeight, 0.001, 0.999);
    return noise - (pow(edge, 8) * 0.2 + 0.25);
}

// The height of a ray's origin in the world.
float originHeightOf(CloudRay ray)
{
    return frame.cameraWorldPosition.y + ray.origin.y;
}

CloudSpan cloudSpan(Detail detail, CloudRay ray)
{
    float slope = abs(ray.direction.y) < MIN_SLOPE ? MIN_SLOPE : ray.direction.y;
    float toBottom = (frame.cloudAltitude - detail.halfHeight - originHeightOf(ray)) / slope;
    float toTop = (frame.cloudAltitude + detail.halfHeight - originHeightOf(ray)) / slope;
    float start = max(min(toBottom, toTop), 0);
    float end = min(max(toBottom, toTop), MAX_RANGE / max(length(ray.direction.xz), MIN_SLOPE));
    if (ray.isHidden() && start >= ray.surfaceDistance)
        end = start;
    return { start, end, detail.stepBlocks };
}

// Where clouds at a distance `along` a ray come from, relative to its origin. Only the height starts at the edge of the
// layer; the rest is a step ahead, as in Complementary Shaders.
float3 cloudOffset(Detail detail, float3 direction, float along)
{
    return direction * along + float3(direction.x, 0, direction.z) * detail.stepBlocks;
}

// Averages `marches` of them. `noise` from 0 to 1.
CloudLayer marchClouds(Detail detail, CloudRay ray, uint marches, float noise)
{
    CloudSpan span = cloudSpan(detail, ray);
    if (span.isEmpty())
        return CloudLayer.none();

    float3 direction = ray.direction;
    float skyShare = ray.skyShare;
    float originHeight = originHeightOf(ray);
    float bottom = frame.cloudAltitude - detail.halfHeight;
    float3 sky = skyGamma(direction, false);
    float beyondSurface = pow2(skyShare * 3.333333 - 2.333333);
    // From above and in rain they keep more of their color at a distance.
    float aboveClouds = saturate((originHeight - bottom) * 0.01);
    float skyFade = lerp(skyShare, 1, 0.4 * max(aboveClouds, pow2(frame.rainFactor)));
    float shade = 1 - 0.2 * (1 - skyFade) * max(pow2(frame.sunVisibility), frame.nightFactor);

    // Clouds are brightest and thinnest around the sun or the moon.
    float cosSun = dot(direction, frame.sunDirection);
    float towardsLight = max(frame.sunVisibility > 0.5 ? cosSun : -cosSun, 0);
    float clearTowardsLight = towardsLight * (1 - frame.rainFactor);
    float silverLining = pow2(towardsLight) * abs(frame.sunVisibility - 0.5) * 2 * (2.5 + frame.rainFactor)
        + 1.5 * frame.rainFactor;
    float glare = pow(clearTowardsLight, 100) * frame.sunVisibility;
    float thinning = 0.5 + 10 * pow(clearTowardsLight, 90);

    float3 stride = direction * detail.stepBlocks;
    float3 lightSum = 0;
    float opacitySum = 0;
    float firstHit = CloudLayer.none().distance;
    for (uint march = 0; march < marches; march++)
    {
        float jitter = frac(noise + float(march) / marches);
        uint stepCount = uint(span.steps() + jitter + 1);
        float3 offset = cloudOffset(detail, direction, span.start + jitter * detail.stepBlocks);
        float3 color = 0;
        float opacity = 0;
        for (uint i = 0; i < stepCount; i++, offset += stride)
        {
            float height = originHeight + offset.y;
            float horizontal = length(offset.xz);
            if (abs(height - frame.cloudAltitude) > detail.halfHeight || horizontal >= MAX_RANGE)
                break;

            float distance = length(offset);
            bool isBeyond = distance > ray.surfaceDistance;
            if (isBeyond && ray.isHidden())
                break;

            float density = cloudDensity(detail, ray.origin + offset, height, -offset.y);
            if (density <= MIN_DENSITY)
                continue;

            firstHit = min(firstHit, distance);
            float thickness = min(density / THICK_DENSITY, 1);
            float lit = (height - bottom) / (2 * detail.halfHeight);
            lit *= 1 + 0.2 * silverLining * (1 - thickness) + glare;
            float3 sampleColor = (skyPalette.cloudAmbient * (0.4 + 0.6 * lit) + skyPalette.cloudLight * lit) * shade;

            // Into the sky with distance.
            float nearness = 1 - horizontal / MAX_RANGE;
            float clearness = pow2(nearness * easeOut(nearness, 2)) * 0.69;
            sampleColor = lerp(sky, sampleColor, lerp(1, clearness, skyFade) * 0.69);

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
    float visibility = (0.5 + 0.5 * skyFade) * (1 - skyPalette.caveShare) / marches;
    float opacity = opacitySum * visibility;
    return { AirLayer(lightSum * visibility, 1 - opacity), firstHit };
}

// A camera ray to a surface at a distance, or to the sky. `skyShare` as in CloudRay.
public CloudRay cameraCloudRay(float3 direction, float distance, float skyShare)
{
    return { frame.eye, direction, distance - 1, skyShare };
}

public CloudSpan cameraCloudSpan(CloudRay ray)
{
    return cloudSpan(CAMERA_DETAIL, ray);
}

// The clouds along a camera ray. `noise` from 0 to 1, spread evenly over neighbouring pixels.
public CloudLayer cloudsBefore(CloudRay ray, uint marches, float noise)
{
    return marchClouds(CAMERA_DETAIL, ray, marches, noise);
}

public float3 cloudOffset(float3 direction, float along)
{
    return cloudOffset(CAMERA_DETAIL, direction, along);
}

// How far along a camera ray its marches meet clouds on average, if the first of them did at this distance. They all
// start within the length of a step. Solves length(cloudOffset(direction, along)) == distance.
public float typicalHit(float3 direction, float distance)
{
    float flatness = 1 - pow2(direction.y);
    float ahead = CLOUD_STEP_BLOCKS * flatness;
    return sqrt(max(pow2(ahead) - CLOUD_STEP_BLOCKS * ahead + pow2(distance), 0)) - ahead + 0.5 * CLOUD_STEP_BLOCKS;
}

// The camera ray that shows the clouds at an offset from the eye, the inverse of cloudOffset. `along` is about how far
// they are along it, at least 1.
public float3 cloudDirection(float3 offset, float along)
{
    // A single step of Newton's method finds the distance that makes the direction a unit vector.
    float flat = dot(offset.xz, offset.xz);
    float high = pow2(offset.y);
    float ahead = along + CLOUD_STEP_BLOCKS;
    float error = flat / pow2(ahead) + high / pow2(along) - 1;
    float slope = 2 * (flat / (pow2(ahead) * ahead) + high / (pow2(along) * along));
    along = max(along + error / max(slope, 1e-6), 0.5 * along);
    ahead = along + CLOUD_STEP_BLOCKS;
    return normalize(offset / float3(ahead, along, ahead));
}

// The clouds before the sky that a ray from `position` has found. In a single march, as reflections are noisy anyway.
// `aurora` is what the sky behind them shows of it.
public CloudLayer reflectedClouds(float3 position, float3 direction, float noise, float3 aurora = 0)
{
    CloudLayer clouds =
        marchClouds(REFLECTION_DETAIL, { position, direction, NO_CLOUDS_DISTANCE, 1 }, 1, noise);
    clouds.applyBlindness();
    clouds.addAurora(aurora);
    return clouds;
}

// How much light of the sun or the moon reaches a position relative to the camera: what the cloud leaves of it that
// its way goes through, in the middle of the layer. So the shadows lie where the clouds in the sky put them, which
// those of Complementary Shaders don't.
public float cloudShadow(float3 position)
{
    if (!frame.has(Feature::CloudShadows))
        return 1;

    float3 toLight = frame.lightDirection;
    float rise = frame.cloudAltitude - (frame.cameraWorldPosition.y + position.y);
    float strength = SHADOW_STRENGTH * smoothstep(SHADOW_MIN_SLOPE, SHADOW_FULL_SLOPE, toLight.y);
    if (rise <= 0 || strength <= 0)
        return 1;

    float3 inLayer = position + toLight * (rise / toLight.y);
    float density = cloudDensity(CAMERA_DETAIL, inLayer, frame.cloudAltitude, 0, SHADOW_OCTAVES);
    return 1 - strength * saturate(density / THICK_DENSITY);
}
