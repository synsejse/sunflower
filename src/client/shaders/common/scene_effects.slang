// What the portals, the enchantment glint and the lights of entities need to know about a frame.
module scene_effects;

// The light of something that moves, like a burning mob. Mirrored in EntityLight.java, 32 bytes. Its positions are relative to the camera.
public struct EntityLight
{
    public float3 position;
    // Half the side of a cube that holds the whole entity, so that it doesn't stand in its own light.
    public float radius;
    public float3 radiance;
    // 0 for an unused slot.
    public float range;
};

// Mirrored in SceneEffects.java.
public static const uint ENTITY_LIGHT_SLOTS = 31;

// Mirrored in SceneEffects.java, 1056 bytes.
public struct SceneEffects
{
    // One more than the last used slot.
    public uint entityLightCount;
    // 0 without glint textures.
    public float glintStrength;
    // Into textures[].
    public uint itemGlintTexture;
    public uint armorGlintTexture;
    // The portal's sprite in the block atlas: its corner, then its size.
    public float4 netherPortalSprite;
    // Where in its block the camera is.
    public float3 cameraBlockFraction;
    // How far the glint has moved over the texture.
    public float2 glintOffset;
    public EntityLight entityLights[ENTITY_LIGHT_SLOTS];
};

[[vk::binding(8, 0)]] public ConstantBuffer<SceneEffects> sceneEffects;
