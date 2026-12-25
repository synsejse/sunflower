// What vanilla draws over the textures of entities and items: the red of a hurt mob, the white of a lit creeper or TNT,
// and the enchantment glint.
module entity_effects;
import common.color;
import common.frame;
import common.math;
import common.scene_effects;
import geometry.ray_traversal;
import geometry.terrain;

// Surface.effects, mirrored in DynamicVertexConsumer.
static const uint WHITE_STEPS = 15;
static const uint EFFECT_HURT = 1 << 4;
static const uint GLINT_SHIFT = 5;
static const uint GLINT_ITEM = 1;
static const uint GLINT_ENTITY = 2;
static const uint GLINT_ARMOR = 3;

// OverlayTexture's red has an alpha of 178, which is the share of the texture that stays.
static const float HURT_SHARE = 1 - 178.0 / 255;
static const float MAX_WHITE_SHARE = 0.75;

// TextureTransform's glint transforms.
static const float ITEM_GLINT_SCALE = 8;
static const float ENTITY_GLINT_SCALE = 0.5;
static const float ARMOR_GLINT_SCALE = 0.16;
// The sine and cosine of 10 degrees.
static const float2 GLINT_ROTATION = float2(0.17364818, 0.98480775);

// Enough to see it in daylight's shade.
static const float GLINT_LIGHT = 3;

// How much something glows that vanilla lights up all by itself. Like glow in emittedLight.
public static const float SELF_LIT_GLOW = 0.7;
// More than SingleQuadParticleMixin gives to particles.
static const float FULL_BLOCK_LIGHT = 0.999;

float3 glint(float2 uv, uint kind)
{
    float scale = kind == GLINT_ITEM ? ITEM_GLINT_SCALE : kind == GLINT_ENTITY ? ENTITY_GLINT_SCALE : ARMOR_GLINT_SCALE;
    float2 scaled = uv * scale;
    float2 rotated = float2(GLINT_ROTATION.y * scaled.x - GLINT_ROTATION.x * scaled.y,
        GLINT_ROTATION.x * scaled.x + GLINT_ROTATION.y * scaled.y);
    uint slot = kind == GLINT_ARMOR ? sceneEffects.armorGlintTexture : sceneEffects.itemGlintTexture;
    float3 texel = textures[NonUniformResourceIndex(slot)].SampleLevel(rotated + sceneEffects.glintOffset, 0).rgb;
    return pow2(texel * sceneEffects.glintStrength);
}

// Both go onto the texture's color, sRGB-encoded as vanilla blends it, and before any light.
public float3 withEntityEffects(Surface surface, float3 color)
{
    if (surface.effects == 0)
        return color;

    if ((surface.effects & EFFECT_HURT) != 0)
        color = lerp(color, float3(1, 0, 0), HURT_SHARE);
    else
        color = lerp(color, 1, float(surface.effects & WHITE_STEPS) / WHITE_STEPS * MAX_WHITE_SHARE);

    uint glintKind = surface.effects >> GLINT_SHIFT;
    return glintKind == 0 ? color : saturate(color + glint(surface.uv, glintKind));
}

// Vanilla adds the glint after all light. Held close to the eye, it would be missed without that in the dark.
public float3 glintLight(Surface surface)
{
    uint glintKind = surface.effects >> GLINT_SHIFT;
    return glintKind == 0 ? 0 : gammaToLinear(glint(surface.uv, glintKind)) * GLINT_LIGHT;
}

// How much of vanilla's light on an entity or a particle is its own, from 0 to 1. The light grid takes the place of
// vanilla's block light, and with it what makes blazes and burning mobs bright themselves.
public float ownLightOf(Surface surface)
{
    bool isFullyLit = frame.has(Feature::EmissiveLights) && frame.has(Feature::EntityLights)
        && surface.blockLight >= FULL_BLOCK_LIGHT;
    return isFullyLit ? 1 : surface.ownLight;
}

public float selfLitGlow(Surface surface)
{
    return SELF_LIT_GLOW * ownLightOf(surface);
}
