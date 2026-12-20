// Complementary Shaders' distant light bokeh: small lights far away would fade as their flame shrinks to less than a
// pixel, so the whole lamp takes on the color of its flame and its light spreads to the neighbouring pixels.
module distant_light_bokeh;
import common.frame;
import common.math;
import lighting.emissive.light_grid;
import material.surface_material;

static const float START_BLOCKS = 60;
static const float FADE_BLOCKS = 200;
// Emitters larger than this are whole blocks, whose texture glows all over or has sides that don't.
static const float MAX_LAMP_RADIUS = 0.3;
static const float SPRITE_TEXELS = 16;

// How much of the effect there is at a distance, from 0 to 1.
public float distantLightShare(float distance)
{
    return frame.has(Feature::DistantLightBokeh) ? saturate((distance - START_BLOCKS) / FADE_BLOCKS) : 0;
}

// The texture color of a glowing surface that the camera sees.
public float3 distantLightAlbedo(float3 albedo, float3 position, float3 geometricNormal, float distance)
{
    float share = distantLightShare(distance);
    Emitter emitter;
    if (share <= 0 || !emitterBehind(position, geometricNormal, emitter) || emitter.radius > MAX_LAMP_RADIUS)
        return albedo;

    // Only where the texture is too fine to be seen.
    float texelsPerPixel = SPRITE_TEXELS * distance * frame.pixelSpread / (2 * emitter.radius);
    share *= saturate(log2(max(texelsPerPixel, 1)) * 0.4);

    // Read as sRGB, the hues of torches, soul torches and redstone torches are about what Complementary paints them
    // with.
    float3 light = emitter.radiance;
    return lerp(albedo, light / max(max3(light.r, light.g, light.b), 1e-4), share);
}

// A filtered torch texel can fall below the material's flame threshold, making a whole torch blink.
// When the core covers only a few traced pixels, integrate its light over the pixel that hit the lamp.
public float3 smallLampEmission(float3 emission, SurfaceMaterial material, float3 position, float3 normal,
                                float3 direction, float distance)
{
    bool torch = material == SurfaceMaterial::Torch || material == SurfaceMaterial::SoulTorch
        || material == SurfaceMaterial::CopperTorch || material == SurfaceMaterial::RedstoneTorch;
    bool lantern = material == SurfaceMaterial::Lantern || material == SurfaceMaterial::SoulLantern
        || material == SurfaceMaterial::CopperLantern;
    if (!frame.has(Feature::DistantLightBokeh) || !(torch || lantern))
        return emission;

    // Two texels across a torch, four across a lantern. Only the traced footprint matters before upscaling.
    float width = (torch ? 2 : 4) / SPRITE_TEXELS;
    float pixel = distance * frame.pixelSpread * frame.pictureSize.y / frame.size.y;
    float share = smoothstep(0.6, 1, pixel / width) * lightGridCoverage(position);
    Emitter emitter;
    if (share <= 0 || !emitterBehind(position, normal, emitter))
        return emission;

    // BlockEmitters puts the light of a torch above the end of the handle.
    float3 offset = emitter.position - position;
    if (torch)
        offset.y -= width;
    float3 radial = offset - direction * dot(direction, offset);
    // A box of width w has variance w² / 12. The two variances add under convolution.
    float variance = (width * width + pixel * pixel) / 12;
    float coverage = exp(-0.5 * dot(radial, radial) / variance) * width * width / (TWO_PI * variance);
    float3 light = emitter.radiance * frame.blockLightIntensity * saturate(coverage);
    return lerp(emission, light, share);
}
