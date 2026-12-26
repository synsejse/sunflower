// What water, glass and other translucent blocks look like and how much light they let through. Traces nothing, see
// translucent_rays.slang and translucency_pass.slang for that. Waves, foam and the color of water are adapted from
// Complementary Shaders. Colors are gamma-encoded unless marked otherwise.
module water_glass;
import common.color;
import common.frame;
import common.math;
import common.noise_texture;
import geometry.terrain;
import geometry.vertex_light_word;
import material.brdf;
import material.drop_rings;
import translucency.wakes;
import translucency.waves;

// SceneBindings binds it: the slopes of waves in red and green and their height in alpha. It repeats after 1.
[[vk::binding(6, 0)]] Sampler2D<float4> waveImage;
// The same for what caustics_pass.slang has drawn.
[[vk::binding(10, 0)]] Sampler2D<float> causticsImage;

// Width of the frame around a block of glass.
static const float GLASS_FRAME = 1.0 / 16;

static const float WAVE_TEXELS = 256;
// Waves narrower than this many texels per pixel would flicker, as nothing smooths them out over time yet.
static const float WAVE_FADE_TEXELS = 8;
// The ripples that break up the mirrored sun, as the ones in waves.slang, and the roughness of water where they are too
// small to see and where they show.
static const float GLITTER_SHARE = 1.3;
static const float MAX_GLITTER_ROUGHNESS = 0.2;
static const float MIN_GLITTER_ROUGHNESS = 0.1;
// How far the waves of waveNormal turn a mirrored ray per block of the surface and at most, both on average.
static const float TURN_PER_BLOCK = 1.3;
static const float MAX_TURN = 0.12;
static const float WATER_IOR = 1.333;
// How far waves may turn a ray, at most. Close to total reflection there would be no limit.
static const float MAX_REFRACTION = 0.1;
// How much higher the rings of rain are than on puddles, which have no waves to hide them.
static const float RAIN_RINGS = 3;
// Water swallows what is behind it as exp(-WATER_DENSITY * distance).
static const float WATER_DENSITY = 0.075;
// What smooth surfaces reflect straight on, gamma-encoded. It is 0.02 of the light for water and 0.04 for glass.
static const float STRAIGHT_REFLECTANCE = 0.15;
// The same of water as a share of light.
static const float WATER_REFLECTANCE = 0.02;
static const float3 FOAM_COLOR = float3(0.9, 0.95, 1.05);
// How bright the hollows in foam are, against its crests.
static const float FOAM_HOLLOWS = 0.6;
// In blocks per second. The distance of an hour is a multiple of what the patterns below repeat after.
static const float FALL_SPEED = 6;
// The patterns on falling water are drawn out along its way, which is how the eye sees them at that speed. Blocks
// across it and along it after which each repeats, the former a divisor of the 1000 of groundPosition.
static const float2 RIBS = float2(5, 50);
static const float2 WIDE_STREAKS = float2(4, 40);
static const float2 NARROW_STREAKS = float2(2, 15);
static const float2 THREADS = float2(8, 60);
// How much faster the narrow streaks fall than the wide ones, so that both change each other's shape.
static const float NARROW_SPEED = 1.25;
// Of the patches of foam where water lands, both across and along, how many blocks per second they drift apart, and of
// the bubbles that they consist of.
static const float WIDE_PATCHES = 8;
static const float NARROW_PATCHES = 5;
static const float CHURN_SPEED = 0.4;
static const float BUBBLES = 2;
// Of the surface of water that doesn't flow, within its block.
static const float FULL_WATER_HEIGHT = 8.0 / 9;
// How deep the ground is, in blocks, where waves no longer break on the shore, and how thick their foam is at most.
static const float SHORE_DEPTH = 0.8;
static const float SHORE_FOAM = 0.75;
// Of the green in the noise image, and how many texels wide what it shows is.
static const float MEAN_CLOUDS = 0.57;
static const float CLOUD_TEXELS = 4;
// After this many blocks of water, white light has the biome's water color. From there on it only gets darker, or
// nothing but blue would be left of it.
public static const float WATER_TINT_BLOCKS = 8;
// That of the last of the TILES.
static const float MAX_CAUSTICS_DEPTH = 16;
// Of the lines, in blocks.
static const float CAUSTICS_WIDTH = 0.1;
static const float SWELL_LINE_WIDTH = 0.5;
// The same of the waves in wakes.slang.
static const float WAKE_LINE_WIDTH = 0.25;
// Deeper down, the light that the swell bundles crosses.
static const float MAX_SWELL_DEPTH = 8;
static const float MAX_WAKE_DEPTH = 4;
static const float MAX_SWELL_LIGHT = 3;
// Farther into water than this, nothing of its color reaches the surface.
static const float MAX_WATER_DEPTH = 64;

// Whether the block this far away in the plane of the face is the same glass, see TranslucentMaterials.connections.
bool isConnected(uint connections, int column, int row)
{
    uint index = uint((row + 1) * 3 + column + 1);
    return (connections >> (index > 4 ? index - 1 : index) & 1) != 0;
}

// Where to sample a surface's texture. Where the frame of a glass block meets the same glass, that is the middle of the
// texture instead, so that blocks next to each other look like one pane.
public float2 connectedUv(Surface surface)
{
    if (surface.connections == 0 || !frame.has(Feature::FancyGlass))
        return surface.uv;

    float3 facing = abs(surface.geometricNormal);
    uint axis = facing.y >= facing.x && facing.y >= facing.z ? 1 : facing.x >= facing.z ? 0 : 2;
    float3 inBlock = surface.sectionPosition - floor(surface.sectionPosition - surface.geometricNormal * 0.01);
    float2 position = float2(inBlock[(axis + 1) % 3], inBlock[(axis + 2) % 3]);
    int2 edge = select(position > 1 - GLASS_FRAME, int2(1), select(position < GLASS_FRAME, int2(-1), int2(0)));
    if (all(edge == 0))
        return surface.uv;

    // The index of (0, 0) is another block's, but then there is no edge to connect.
    bool columnConnected = edge.x == 0 || isConnected(surface.connections, edge.x, 0);
    bool rowConnected = edge.y == 0 || isConnected(surface.connections, 0, edge.y);
    bool cornerConnected = any(edge == 0) || isConnected(surface.connections, edge.x, edge.y);
    return columnConnected && rowConnected && cornerConnected ? surface.mapping.uvMiddle : surface.uv;
}

// Whether the camera sees anything of a translucent surface whose texture has this alpha there.
public bool isLayerVisible(Surface surface, float alpha, float minAlpha)
{
    if (isWater(surface.translucentBlock))
        return true;
    if (surface.isCovered && frame.has(Feature::FancyGlass))
        return false;
    return alpha >= minAlpha || surface.translucentBlock == TranslucentBlock::Glass && frame.has(Feature::FancyGlass);
}

// How much waves show whose image a pixel covers this much of.
float waveContrast(float footprint)
{
    return 1 / (1 + pow2(footprint * WAVE_TEXELS / WAVE_FADE_TEXELS));
}

// `footprint` is the width of a pixel in the same units as `position`.
float2 waveSlope(float2 position, float footprint)
{
    return (waveImage.SampleLevel(position, 0).rg - 0.5) * waveContrast(footprint);
}

// Two tangents and the normal, as rows.
float3x3 waterBasis(float3 normal)
{
    if (abs(normal.y) > 0.5)
    {
        float3 tangent = normalize(float3(normal.y, -normal.x, 0));
        return float3x3(tangent, cross(tangent, normal), normal);
    }
    float3 tangent = normalize(cross(float3(0, 1, 0), normal));
    return float3x3(tangent, cross(tangent, normal), normal);
}

// The width of a pixel on a surface that far away. Grazing views stretch it, but only in one direction.
float footprintOn(Surface surface, float3 direction, float distance)
{
    return distance * frame.pixelSpread / sqrt(max(abs(dot(surface.geometricNormal, direction)), 0.05));
}

// The rings of rain on water under the open sky, as in dropRings.
float2 rainRings(Surface surface, float distance)
{
    if (!frame.has(Feature::RainPuddles) || frame.dimension != Dimension::Overworld || frame.rainFactor <= 0
        || abs(surface.geometricNormal.y) < 0.5)
        return 0;

    // Leaves and all other roofs take at least one light level away.
    float exposure = saturate(surface.skyLight * 15 - 14) * saturate(1 - frame.inDry - frame.inSnowy);
    return dropRings(frame.cameraWorldPosition.xz + surface.position.xz, distance) * exposure * RAIN_RINGS;
}

// How far rain and whatever moves through water tilt its normal along x and z, on top of the waves.
public float2 ringsOn(Surface surface, float distance, bool mayRain)
{
    float2 rings = -wakeAt(surface.position).slope;
    return mayRain ? rings + rainRings(surface, distance) : rings;
}

bool isFalling(Surface surface)
{
    return surface.air > 0 && abs(surface.geometricNormal.y) < 0.5;
}

// Blocks across falling water and along its way, which patterns on it move with.
float2 fallPosition(Surface surface)
{
    float2 ground = groundPosition(surface.position);
    float across = abs(surface.geometricNormal.x) > abs(surface.geometricNormal.z) ? ground.y : ground.x;
    return float2(across, frame.cameraWorldPosition.y + surface.position.y + FALL_SPEED * frame.seconds);
}

// `rings` are those of ringsOn.
float3 waveNormal(Surface surface, float3 direction, float distance, float2 rings)
{
    float3 flat = surface.geometricNormal;
    if (!frame.has(Feature::WaterWaves))
        return flat;

    if (isFalling(surface))
    {
        float2 rib = waveSlope(fallPosition(surface) / RIBS, footprintOn(surface, direction, distance) / RIBS.x);
        // Drawn out like that, they are as much flatter along the way.
        rib.y *= RIBS.x / RIBS.y;
        return mul(normalize(float3(rib * WAVE_SLOPE * SWELL_SHARE, 1)), waterBasis(flat));
    }

    float2 position = wavePosition(surface.position) * WAVES_PER_POSITION;
    float2 wind = waveWind() * WAVES_PER_POSITION;
    float footprint = footprintOn(surface, direction, distance) / TILE_BLOCKS;
    float2 slope = waveSlope(position + wind, footprint) * WAVES_SHARE
        + waveSlope(position * 4 - 2 * wind, footprint * 4) * RIPPLES_SHARE
        + waveSlope(position * 0.25 - 0.5 * wind, footprint * 0.25) * SWELL_SHARE
        + waveSlope(position * 0.05 - 0.05 * wind, footprint * 0.05) * 2;
    // Waves hide each other's far sides from a low angle, which makes the water look calmer.
    float grazing = saturate(1 + dot(flat, direction));
    slope *= WAVE_SLOPE * (1 - 0.7 * grazing);
    float3 normal = mul(normalize(float3(slope, 1)), waterBasis(flat));
    return normalize(normal + float3(rings.x, 0, rings.y) * flat.y);
}

// How wide, at distance 1, what a pixel of a translucent surface mirrors is. Waves turn the rays of neighbouring pixels
// apart, the more of the waves a pixel covers, up to as far as the slopes of any two of them differ.
public float mirrorSpread(Surface surface, float3 direction, float distance)
{
    if (!isWater(surface.translucentBlock) || !frame.has(Feature::WaterWaves))
        return frame.textureSpread;

    float turn = TURN_PER_BLOCK * footprintOn(surface, direction, distance);
    return frame.textureSpread + turn / (1 + turn / MAX_TURN);
}

// How much of the sun's light water mirrors, with `normal` from waveNormal. Only this shows the finest ripples, as
// nothing else in the mirror is small and bright enough.
public float glitter(Surface surface, float3 normal, float3 direction, float distance)
{
    float contrast = 0;
    if (frame.has(Feature::WaterWaves) && !isFalling(surface))
    {
        float2 position = (wavePosition(surface.position) * 16 + 4 * waveWind()) * WAVES_PER_POSITION;
        float footprint = footprintOn(surface, direction, distance) / TILE_BLOCKS * 16;
        contrast = waveContrast(footprint);
        float2 slope = waveSlope(position, footprint) * GLITTER_SHARE * WAVE_SLOPE;
        normal = normalize(normal + mul(float3(slope, 0), waterBasis(surface.geometricNormal)));
    }
    return specularResponse(normal, -direction, frame.lightDirection,
        lerp(MAX_GLITTER_ROUGHNESS, MIN_GLITTER_ROUGHNESS, contrast));
}

// Where a ray goes on behind a water surface. Only the waves turn it, by as much as Snell's law says: what still water
// does to it would move blocks away from where the crosshair finds them. `rings` are those of ringsOn.
public float3 refractedDirection(Surface surface, float3 direction, float distance, float2 rings)
{
    float3 flat = surface.geometricNormal;
    float ratio = surface.translucentBlock == TranslucentBlock::WaterInside ? WATER_IOR : 1 / WATER_IOR;
    float3 expected = refract(direction, flat, ratio);
    float3 bent = refract(direction, waveNormal(surface, direction, distance, rings), ratio);
    if (all(expected == 0) || all(bent == 0))
        return direction;

    float3 turn = bent - expected;
    turn *= min(1, MAX_REFRACTION / max(length(turn), 1e-6));
    float3 turned = normalize(direction + turn);
    return dot(turned, flat) < 0 ? turned : direction;
}

// Where the light that comes from a direction in the air comes from below still water, after Snell's law. However low
// the sun is, that is at least 41° above the horizon.
public float3 lightDirectionInWater(float3 direction)
{
    float2 across = direction.xz / WATER_IOR;
    return float3(across.x, sqrt(1 - dot(across, across)), across.y);
}

// The share of that light that gets through the surface, after Schlick. The rest is what the water mirrors.
public float shareIntoWater(float3 direction)
{
    float grazing = 1 - saturate(direction.y);
    return (1 - WATER_REFLECTANCE) * (1 - pow4(grazing) * grazing);
}

// One translucent surface as the camera sees it, before any light falls on it.
public struct LayerMaterial
{
    public float3 color;
    // Of the color, over what is behind.
    public float opacity;
    public float3 normal;
    // The share of a mirror image that lies over both.
    public float reflectance;

    // How much of a pixel it takes from what is behind it.
    public float shownShare()
    {
        return 1 - (1 - reflectance) * (1 - opacity);
    }
};

// How much a smooth surface reflects, after Schlick. The powers are lower than for linear light.
public float reflectanceOf(float3 normal, float3 direction, bool isInside)
{
    float cosine = abs(dot(normal, direction));
    // From within water, the angle outside of it counts. Light that can't get out at any angle is all reflected.
    if (isInside)
        cosine = sqrt(saturate(1 - WATER_IOR * WATER_IOR * (1 - cosine * cosine)));
    float grazing = saturate(1 - cosine);
    return lerp(STRAIGHT_REFLECTANCE, 1, grazing * grazing * grazing);
}

// The share of what is behind water that this much of it hides.
public float waterOpacity(float depth)
{
    return 1 - 0.75 * exp(-WATER_DENSITY * max(depth, 0));
}

// How far into `length` of water a ray has come when it has passed this share of all that colors it on the way.
public float waterDepthAt(float share, float length)
{
    float all = 1 - exp(-WATER_DENSITY * min(length, MAX_WATER_DEPTH));
    return -log(1 - share * all) / WATER_DENSITY;
}

// How much air there is in the water where the ground is less than a bit below the surface. `groundHeight` is relative
// to the camera.
float airAtShore(Surface surface, float groundHeight)
{
    // Only on the surface of full blocks of water, not on what flows away or stands in a cauldron.
    float height = frac(frame.cameraWorldPosition.y + surface.position.y);
    if (abs(height - FULL_WATER_HEIGHT) > 0.01)
        return 0;
    return saturate(1 - (surface.position.y - groundHeight) / SHORE_DEPTH);
}

// The green of the noise image, evened out where its shapes are narrower than a pixel. `width` is that of the image.
float cloudsAt(float2 position, float width, float footprint)
{
    float shape = width * NOISE_FEATURE_WIDTH * CLOUD_TEXELS;
    return MEAN_CLOUDS + (sampleNoise(position).g - MEAN_CLOUDS) / (1 + pow2(footprint / shape));
}

// How much of the water foam covers with this much air in it. `clouds` is that of cloudsAt.
float foamOf(float air, float clouds)
{
    return air > 0 ? smoothstep(lerp(0.8, 0.35, air), lerp(1, 0.7, air), clouds) : 0;
}

struct Foam
{
    // The share of the water that it covers.
    float cover;
    // How bright it is, gamma-encoded. Without that, water that is white all over would look like a wall.
    float shade;

    __init()
    {
        cover = 0;
        shade = 1;
    }

    __init(float cover, float clouds)
    {
        this.cover = cover;
        shade = lerp(FOAM_HOLLOWS, 1, smoothstep(MEAN_CLOUDS - 0.2, MEAN_CLOUDS + 0.2, clouds));
    }
};

// White water, from the air that it takes in as it falls or as waves break: streaks that run down with it, and patches
// where it lies. `groundHeight` is that of airAtShore.
Foam whiteWaterOn(Surface surface, float groundHeight, float footprint)
{
    if (!frame.has(Feature::WaterFoam))
        return Foam();

    if (isFalling(surface))
    {
        float2 position = fallPosition(surface);
        float clouds = 0.6 * cloudsAt(position / WIDE_STREAKS, WIDE_STREAKS.x, footprint)
            + 0.4 * cloudsAt(position / NARROW_STREAKS * float2(1, NARROW_SPEED), NARROW_STREAKS.x, footprint);
        float threads = 0.6 + 0.5 * sampleNoise(position / THREADS).r;
        return Foam(saturate(foamOf(surface.air, clouds) * threads), clouds);
    }

    if (abs(surface.geometricNormal.y) < 0.5)
        return Foam();
    float air = max(surface.air, wakeAt(surface.position).foam);
    float shore = surface.geometricNormal.y > 0.99 ? airAtShore(surface, groundHeight) : 0;
    if (max(air, shore) <= 0)
        return Foam();

    float2 position = groundPosition(surface.position);
    float drift = CHURN_SPEED * frame.seconds;
    float clouds = 0.3 * cloudsAt((position + drift) / WIDE_PATCHES, WIDE_PATCHES, footprint)
        + 0.3 * cloudsAt((position - drift) / NARROW_PATCHES, NARROW_PATCHES, footprint)
        + 0.4 * cloudsAt(position / BUBBLES, BUBBLES, footprint);
    return Foam(max(foamOf(air, clouds), SHORE_FOAM * foamOf(shore, clouds)), clouds);
}

// What a translucent surface is made of. `texel` is its texture times its tint, `depth` how much water there is behind
// the surface along the ray, and `groundHeight` as for airAtShore.
public LayerMaterial layerMaterial(Surface surface, float4 texel, float3 direction, float distance, float depth,
                                   float groundHeight)
{
    LayerMaterial material = { texel.rgb, texel.a, surface.normal, 0 };
    if (!isWater(surface.translucentBlock))
    {
        if (surface.translucentBlock != TranslucentBlock::None)
            material.reflectance = reflectanceOf(surface.normal, direction, false);
        return material;
    }

    bool isInside = surface.translucentBlock == TranslucentBlock::WaterInside;
    Foam foam = whiteWaterOn(surface, groundHeight, footprintOn(surface, direction, distance));
    float3 tint = saturate(surface.tint.rgb);
    material.color = lerp(0.375 * tint * (2 - tint) * float3(1, 0.85, 0.8), FOAM_COLOR * foam.shade, foam.cover);
    // From within, all of the water is in front of the surface.
    material.opacity = lerp(isInside ? 0 : waterOpacity(depth), 1, foam.cover);
    material.normal = waveNormal(surface, direction, distance, ringsOn(surface, distance, true));
    material.reflectance = reflectanceOf(material.normal, direction, isInside) * (1 - foam.cover);
    return material;
}

float causticsIn(float2 place, uint tile)
{
    return causticsImage.SampleLevel(causticsTexel(place, tile) / CAUSTICS_SIZE, 0);
}

// The same of the swell, which repeats too late for the tiles of caustics_pass.slang. The light that it bundles doesn't
// cross on its way down, so the area that a piece of the surface lights up tells how bright it is there.
float swellLight(float2 position, float depth)
{
    static const float TEXEL = 1 / WAVE_TEXELS;
    float2 place = position * 0.25 - 0.5 * waveWind() * WAVES_PER_POSITION;
    float2 alongX = waveImage.SampleLevel(place + float2(TEXEL, 0), 0).rg
        - waveImage.SampleLevel(place - float2(TEXEL, 0), 0).rg;
    float2 alongZ = waveImage.SampleLevel(place + float2(0, TEXEL), 0).rg
        - waveImage.SampleLevel(place - float2(0, TEXEL), 0).rg;
    float shift = BEND * min(depth, MAX_SWELL_DEPTH) * WAVE_SLOPE * SWELL_SHARE;
    float scale = shift * 0.25 / TILE_BLOCKS / (2 * TEXEL);
    alongX *= scale;
    alongZ *= scale;
    float area = (1 - alongX.x) * (1 - alongZ.y) - alongX.y * alongZ.x;
    return 1 / max(area, 1 / MAX_SWELL_LIGHT);
}

// The same of the waves in wakes.slang, after how much they bend the surface.
float wakeLight(float3 surfacePosition, float depth)
{
    float area = 1 + BEND * min(depth, MAX_WAKE_DEPTH) * wakeAt(surfacePosition).bend;
    return 1 / max(area, 1 / MAX_SWELL_LIGHT);
}

// The light that waves bundle, 1 on average, `depth` blocks below where it goes through the surface of water, for a
// pattern that is seen in dots as wide as `footprint`.
public float causticsAt(float3 surfacePosition, float depth, float footprint)
{
    if (!frame.has(Feature::WaterCaustics))
        return 1;

    float2 position = wavePosition(surfacePosition) * WAVES_PER_POSITION;
    float2 place = frac(position);
    float tile = clamp(log2(max(depth, 1)), 0, TILES - 1);
    uint above = min(uint(tile), TILES - 2);
    float light = lerp(causticsIn(place, above), causticsIn(place, above + 1), tile - above);

    // It takes some depth to bring light together, and much more scatters it again.
    float contrast = min(depth, 1) * min(MAX_CAUSTICS_DEPTH / depth, 1);
    return lerp(1, light, contrast / (1 + pow2(footprint / CAUSTICS_WIDTH)))
        * lerp(1, swellLight(position, depth), contrast / (1 + pow2(footprint / SWELL_LINE_WIDTH)))
        * lerp(1, wakeLight(surfacePosition, depth), contrast / (1 + pow2(footprint / WAKE_LINE_WIDTH)));
}

// Light that a face of anything but water lets through, linear.
public float3 transmittanceOf(Surface surface, float4 texel)
{
    if (surface.translucentBlock == TranslucentBlock::TintedGlass || texel.a > 0.99)
        return 0;

    // The faces are all that there is of a block, so even a thin color has to stand for the glass between them.
    return gammaToLinear(lerp(1, texel.rgb, pow(texel.a, 0.25)));
}

// Light that is left after a way through water, linear.
public float3 waterTransmittance(float depth, float3 tint)
{
    float tinting = clamp(depth / WATER_TINT_BLOCKS, 0, 1);
    return pow(srgbToLinear(max(tint, 0.01)), tinting) * exp(-WATER_DENSITY * max(depth - WATER_TINT_BLOCKS, 0));
}
