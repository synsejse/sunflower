// The colors of sky, sun, moon, fog and shade: those of Complementary Unbound, as sky_palette_pass.slang finds them for
// each frame. All are gamma-encoded unless they say otherwise, as that is how the formulas mix them.
module atmosphere;
import common.color;
import common.frame;
import common.math;

public static const float3 LAVA_AMBIENT = float3(0.15, 0.06, 0.01);

public static const float3 END_SKY = float3(0.15675, 0.1155, 0.2475);
public static const float3 END_LIGHT = float3(0.68, 0.51, 1.07);
public static const float3 END_ORANGE = float3(1.0, 0.3, 0.0);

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
    // Of highlights of the sun, the moon and the End's light, as bright as they are before the surface's own share.
    public float3 highlight;
    // What the Overworld's air scatters of `light`.
    public float3 lightshaft;
    public float3 cloudAmbient;
    public float3 cloudLight;
    public float3 caveFog;
    public float3 waterFog;
    public float3 sunset;
    public SkyGradient day;
    public SkyGradient night;
};

[[vk::binding(9, 0)]] public ConstantBuffer<SkyPalette> skyPalette;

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
    return color + (END_ORANGE + END_LIGHT) * (frame.endFlashIntensity * 0.2 * facing);
}

// Radiance of the light from frame.lightDirection on a surface that faces it, linear and over pi. The formulas add it
// to the ambient light before they decode both, so on its own it is what it brings to the sum. Some foliage gets a
// `boost`.
public float3 celestialLight(float boost = 1)
{
    float3 sum = gammaToLinear(skyPalette.light * boost + skyPalette.ambient);
    return (sum - skyPalette.linearAmbient) * frame.lightStrength;
}

// What is left of celestialLight if something tints the light, whose color `tint` multiplies gamma-encoded.
public float3 celestialShare(float3 tint)
{
    if (all(tint == 0) || all(tint == 1))
        return tint;

    float3 dark = skyPalette.linearAmbient;
    float3 light = skyPalette.light;
    float3 ambient = skyPalette.ambient;
    return (gammaToLinear(light * tint + ambient) - dark) / max(gammaToLinear(light + ambient) - dark, 1e-6);
}

// How bright highlights are, which is all that the phase of the moon changes.
public float highlightStrength()
{
    if (frame.dimension != Dimension::Overworld || frame.moonPhase == 0)
        return 1;
    return pow2(lerp(frame.moonPhase == 4 ? 0.6 : 0.85, 1, pow2(frame.sunVisibility)));
}
