// Camera rays and reflections march through the Overworld's cloud layer.
// Noise and color constants adapted from Complementary Unbound.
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
// How much more of them there is when seen from above, in rain, and on top of that in a thunderstorm.
static const float ABOVE_AMOUNT = 0.1;
static const float RAIN_AMOUNT = 0.4;
static const float THUNDER_AMOUNT = 0.25;
// Horizontal blocks to where the last clouds have faded away.
static const float MAX_RANGE = 4000;
// Less than this is no cloud at all.
static const float MIN_DENSITY = 1e-5;
// Keeps rays from running along the layer forever.
static const float MIN_SLOPE = 1e-5;

// Where there are no marches of earlier frames to average, several at once do instead: in reflections, and in
// camera_clouds_pass.slang where the past shows something else. The fewer steps each one takes, the noisier and cheaper
// it is, so that all pixels get about SAMPLES in total.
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

// Half the height of the layer.
static const float HALF_HEIGHT = 16;
// Of a march, far from the camera. This much of the thickest cloud is opaque.
public static const float CLOUD_STEP_BLOCKS = 32;
// Nearby clouds take steps of this share of their distance and at least so many blocks. A single step from within the
// clouds to a surface close by would find either all or nothing.
static const float NEAR_STEP_SHARE = 0.25;
static const float MIN_STEP_BLOCKS = 4;
static const float AMOUNT = 1.14;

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

// How much of a rainbow the clouds may hide. It stands in the rain that falls out of them, so that they are behind it for
// whoever is below them.
public float cloudsHideRainbow()
{
    float bottom = frame.cloudAltitude - HALF_HEIGHT;
    return smoothstep(bottom - HALF_HEIGHT, bottom, frame.cameraWorldPosition.y);
}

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

    // Also if a surface hides all of it.
    public bool isEmpty()
    {
        return end <= start;
    }

    // Not always whole.
    float steps()
    {
        return (end - start) / CLOUD_STEP_BLOCKS;
    }

    // How many of them give a smooth picture within a single frame.
    public uint marches()
    {
        return clamp(uint(SAMPLES / (steps() + 1)), MIN_MARCHES, MAX_MARCHES);
    }
};

// At a position relative to the camera. `height` is the position's real one and `depth` how far it lies below the eye.
// Nothing is there unless the result is positive.
float cloudDensity(float3 position, float height, float depth, uint octaves = OCTAVES)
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
    noise *= AMOUNT * (BASE_AMOUNT + ABOVE_AMOUNT * saturate(depth / (2 * HALF_HEIGHT))
        + RAIN_AMOUNT * frame.rainFactor + THUNDER_AMOUNT * frame.thunderFactor);

    // Clouds only taper off right at the top and the bottom of the layer, which makes them look puffy.
    float edge = clamp(abs(frame.cloudAltitude - height) / HALF_HEIGHT, 0.001, 0.999);
    return noise - (pow(edge, 8) * 0.2 + 0.25);
}

// The height of a ray's origin in the world.
float originHeightOf(CloudRay ray)
{
    return frame.cameraWorldPosition.y + ray.origin.y;
}

public CloudSpan cloudSpan(CloudRay ray)
{
    float slope = abs(ray.direction.y) < MIN_SLOPE ? MIN_SLOPE : ray.direction.y;
    float toBottom = (frame.cloudAltitude - HALF_HEIGHT - originHeightOf(ray)) / slope;
    float toTop = (frame.cloudAltitude + HALF_HEIGHT - originHeightOf(ray)) / slope;
    float start = max(min(toBottom, toTop), 0);
    float end = min(max(toBottom, toTop), MAX_RANGE / max(length(ray.direction.xz), MIN_SLOPE));
    if (ray.isHidden() && start >= ray.surfaceDistance)
        end = start;
    return { start, end };
}

// The clouds along a ray, on average over so many marches. `noise` from 0 to 1, spread evenly over neighbouring pixels.
public CloudLayer marchClouds(CloudRay ray, uint marches, float noise)
{
    CloudSpan span = cloudSpan(ray);
    if (span.isEmpty())
        return CloudLayer.none();

    float3 direction = ray.direction;
    float skyShare = ray.skyShare;
    float originHeight = originHeightOf(ray);
    float bottom = frame.cloudAltitude - HALF_HEIGHT;
    float3 sky = skyGamma(direction, false);
    float beyondSurface = pow2(skyShare * 3.333333 - 2.333333);
    // From above and in rain they keep more of their color at a distance.
    float aboveClouds = saturate((originHeight - bottom) * 0.01);
    float skyFade = lerp(skyShare, 1, 0.4 * max(aboveClouds, pow2(frame.rainFactor)));
    float shade = 1 - 0.2 * (1 - skyFade) * max(pow2(frame.sunVisibility), frame.nightFactor);

    // Clouds are brightest around the sun or the moon, whichever gives more light, and thinnest around both.
    float cosSun = dot(direction, frame.sunDirection);
    float towardsLight = max(frame.sunVisibility > 0.5 ? cosSun : -cosSun, 0);
    float clearTowardsLight = towardsLight * (1 - frame.rainFactor);
    float silverLining = pow2(towardsLight) * abs(frame.sunVisibility - 0.5) * 2 * (2.5 + frame.rainFactor)
        + 1.5 * frame.rainFactor;
    float glare = pow(clearTowardsLight, 100) * frame.sunVisibility;
    float thinning = 0.5 + 10 * pow(abs(cosSun) * (1 - frame.rainFactor), 90);

    float end = ray.isHidden() ? min(span.end, ray.surfaceDistance) : span.end;
    float horizontalShare = length(direction.xz);
    float3 lightSum = 0;
    float opacitySum = 0;
    float firstHit = CloudLayer.none().distance;
    for (uint march = 0; march < marches; march++)
    {
        float jitter = frac(noise + float(march) / marches);
        float3 color = 0;
        float opacity = 0;
        float start = span.start;
        while (start < end)
        {
            // The last one ends early, and counts for less.
            float blocks = min(clamp(start * NEAR_STEP_SHARE, MIN_STEP_BLOCKS, CLOUD_STEP_BLOCKS), end - start);
            float distance = start + jitter * blocks;
            start += blocks;

            float3 offset = direction * distance;
            float height = originHeight + offset.y;
            float horizontal = horizontalShare * distance;
            float density = cloudDensity(ray.origin + offset, height, -offset.y);
            if (density <= MIN_DENSITY)
                continue;

            firstHit = min(firstHit, distance);
            float thickness = min(density / THICK_DENSITY, 1);
            float lit = (height - bottom) / (2 * HALF_HEIGHT);
            lit *= 1 + 0.2 * silverLining * (1 - thickness) + glare;
            float3 sampleColor = (skyPalette.cloudAmbient * (0.4 + 0.6 * lit) + skyPalette.cloudLight * lit) * shade;
            // It shines through where they are thin.
            sampleColor += lightningInClouds(ray.origin + offset) * (1 - 0.6 * thickness);

            // Into the sky with distance.
            float nearness = saturate(1 - horizontal / MAX_RANGE);
            float clearness = pow2(nearness * easeOut(nearness, 2)) * 0.69;
            sampleColor = lerp(sky, sampleColor, lerp(1, clearness, skyFade) * 0.69);

            float share = blocks / CLOUD_STEP_BLOCKS;
            color = lerp(color, sampleColor, 1 - pow(opacity, share));
            opacity += share * thickness * pow(min(nearness, 0.8) * 1.25, thinning)
                * (distance > ray.surfaceDistance ? beyondSurface : 1);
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

// The clouds before the sky that a ray from `position` has found. On water, only TAA or the upscaler smooths them.
public CloudLayer reflectedClouds(float3 position, float3 direction, float noise)
{
    CloudRay ray = { position, direction, NO_CLOUDS_DISTANCE, 1 };
    CloudLayer clouds = marchClouds(ray, cloudSpan(ray).marches(), noise);
    clouds.applyBlindness();
    return clouds;
}

// Sample the cloud layer halfway up along the light direction so the shadows move with the visible clouds.
public float cloudShadow(float3 position)
{
    // Lightning strikes below the clouds.
    if (!frame.has(Feature::CloudShadows) || frame.lightningLight > 0)
        return 1;

    float3 toLight = frame.lightDirection;
    float rise = frame.cloudAltitude - (frame.cameraWorldPosition.y + position.y);
    float strength = SHADOW_STRENGTH * smoothstep(SHADOW_MIN_SLOPE, SHADOW_FULL_SLOPE, toLight.y);
    if (rise <= 0 || strength <= 0)
        return 1;

    float3 inLayer = position + toLight * (rise / toLight.y);
    float density = cloudDensity(inLayer, frame.cloudAltitude, 0, SHADOW_OCTAVES);
    return 1 - strength * saturate(density / THICK_DENSITY);
}
