// The light on rain and snow, adapted from Complementary Shaders. See weather_pass.slang for what falls.
module weather;
import common.frame;
import geometry.terrain;
import sky.atmosphere;

public static const float3 RAIN_TINT = float3(0.925, 0.96, 1.0);
static const float3 BLOCK_LIGHT = float3(0.1775, 0.104, 0.077);
// How much of a flash of lightning shows on what falls.
static const float LIGHTNING_ON_DROPS = 0.8;
// Of splashes and drips. They are only a texel or two wide, so with as little as rain they would hardly show.
static const float DROP_OPACITY = 0.4;

// Gamma-encoded.
public float3 fallingLight(float skyLight, float blockLight)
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
