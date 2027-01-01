// Sky, sun, moon, fog and shade use palette formulas adapted from Complementary Unbound.
// sky_palette_pass.slang computes the colors each frame. They are gamma-encoded unless marked otherwise.
module atmosphere;
import common.color;
import common.frame;
import common.math;

public static const float3 LAVA_AMBIENT = float3(0.15, 0.06, 0.01);

public static const float3 END_ORANGE = float3(1.0, 0.3, 0.0);
public static const float3 END_FLASH = float3(1.68, 0.81, 1.07);
// How bright the End's sky is, against its light.
static const float END_SKY_SHARE = 0.23;
// Of the light in vanilla's biomes, BiomeAir.END_COLOR.
static const float END_LUMINANCE = 0.367;

public static const float3 LIGHTNING_COLOR = float3(0.78, 0.87, 1.0);
// Around a bolt, where clouds still get half of its light.
static const float LIGHTNING_RADIUS_BLOCKS = 110;

// The Overworld's sky overhead, above the horizon and below it.
public struct SkyGradient
{
    public float3 up;
    public float3 middle;
    public float3 down;
};

// All that depends on nothing but the frame. No pass but the one that writes it works any of this out.
public struct SkyPalette
{
    // Of the light that comes from frame.lightDirection.
    public float3 light;
    // How much of the surroundings is cave.
    public float caveShare;
    // Of the light that comes from everywhere under the open sky.
    public float3 ambient;
    // What the Overworld's sky looks like on average, linear.
    public float averageLuminance;
    // `ambient` decoded.
    public float3 linearAmbient;
    // How much the last warm light gathers towards the sun and the horizon. In the padding of SceneBindings' 256 bytes.
    public float horizonFocus;
    // What the Overworld's air scatters of `light`.
    public float3 lightshaft;
    // What frame.nightBrightness leaves of gamma-encoded colors in this moment, 1 by day. Those here have it already.
    public float nightLight;
    public float3 cloudAmbient;
    public float3 cloudLight;
    // Fraction of each color lost to cave fog at full thickness, including caveShare.
    public float3 caveAbsorption;
    public float3 waterFog;
    public float3 sunset;
    public SkyGradient day;
    public SkyGradient night;
};

[[vk::binding(9, 0)]] public ConstantBuffer<SkyPalette> skyPalette;

// What a flash of lightning adds to the clouds at a place seen from the camera.
public float3 lightningInClouds(float3 offset)
{
    float distance = length(offset.xz - frame.lightningOffset.xz) / LIGHTNING_RADIUS_BLOCKS;
    return LIGHTNING_COLOR * (frame.lightningFlash / (1 + pow2(distance)));
}

// How much of its color a thunderstorm leaves the sky, and a wither that of any dimension.
public float3 skyInStorm()
{
    return lerp(1, float3(0.56, 0.59, 0.66), frame.thunderFactor);
}

// Of the End's sky and haze, gamma-encoded.
public float3 endSky()
{
    return frame.biomeColor * END_SKY_SHARE;
}

// How bright the light of a biome in the End is, against that of vanilla's biomes.
public float endBrightness()
{
    return luminance(pow2(frame.biomeColor)) / END_LUMINANCE;
}

public float blindnessOrDarkness()
{
    return max(frame.blindness, frame.darkness);
}

// What the Nether's lava and the End's flashes add to skyPalette.ambient for surfaces that face a direction.
public float3 ambientColorFrom(float3 direction)
{
    float3 color = skyPalette.ambient;
    if (frame.dimension == Dimension::Nether)
        return color + LAVA_AMBIENT * pow2(max(-direction.y, 0)) * (0.7 + 0.35 * frame.screenBrightness);
    if (frame.dimension != Dimension::End)
        return color;

    // Flashes light the island from high above the beams, wherever they are in the sky.
    float3 flash = normalize(float3(frame.endFlashDirection.x, 10, frame.endFlashDirection.z));
    float facing = pow4(0.5 + 0.5 * dot(direction, flash));
    return color + END_FLASH * (frame.endFlashIntensity * 0.2 * facing);
}

// Radiance of the light from frame.lightDirection on a surface that faces it, linear and over pi. The formulas add it
// to the ambient light before they decode both, so on its own it is what it brings to the sum.
public float3 celestialLight()
{
    return (gammaToLinear(skyPalette.light + skyPalette.ambient) - skyPalette.linearAmbient) * frame.lightStrength;
}
