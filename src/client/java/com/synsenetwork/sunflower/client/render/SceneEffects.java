package com.synsenetwork.sunflower.client.render;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.EntityLights;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/**
 * The uniform buffer {@code SceneEffects} of {@code scene_effects.slang}: portals, the enchantment glint, and the
 * lights of entities. Apart from {@link FrameUniforms}, as only the passes that trace need it.
 */
final class SceneEffects implements AutoCloseable {
    // Byte offsets into SceneEffects, mirrored in scene_effects.slang.
    private static final int OFFSET_TOGGLES = 0;
    private static final int OFFSET_GLINT_STRENGTH = 12;
    private static final int OFFSET_NETHER_PORTAL = 16;
    private static final int OFFSET_GLINT = 32;
    private static final int OFFSET_CAMERA_FRACTION = 48;
    private static final int OFFSET_ENTITY_LIGHTS_TOGGLE = 60;
    private static final int OFFSET_LIGHTS = 64;
    private static final int LIGHT_BYTES = 32;
    private static final int SIZE_BYTES = OFFSET_LIGHTS + EntityLights.SLOTS * LIGHT_BYTES;

    // TextureTransform.setupGlintTexturing's speeds.
    private static final double GLINT_TIME_SCALE = 8;
    private static final long GLINT_PERIOD_U_MS = 110_000;
    private static final long GLINT_PERIOD_V_MS = 30_000;

    private static final Identifier NETHER_PORTAL = Identifier.withDefaultNamespace("block/nether_portal");

    private final TextureTable textures;
    private final EntityLights lights;
    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];

    SceneEffects(VkContext ctx, TextureTable textures, EntityLights lights) {
        this.textures = textures;
        this.lights = lights;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = VkBufferAlloc.hostVisible(ctx, "scene effects", SIZE_BYTES,
                    VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    VkBufferAlloc buffer(int frame) {
        return this.buffers[frame];
    }

    /** Also registers the glint's textures, so it has to come before the texture table is written. */
    void write(int frame, Vec3 camera) {
        ByteBuffer out = this.buffers[frame].mapped();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        int lightCount = config.entityDynamicLights ? this.writeLights(out, camera) : 0;
        out.putInt(OFFSET_TOGGLES, config.specialPortals ? 1 : 0)
                .putInt(OFFSET_TOGGLES + 4, config.portalEdgeEffect ? 1 : 0)
                .putInt(OFFSET_TOGGLES + 8, lightCount)
                .putInt(OFFSET_ENTITY_LIGHTS_TOGGLE, config.entityDynamicLights ? 1 : 0);

        this.writeGlint(out);

        @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
        var atlas = (TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        var portal = atlas.getSprite(NETHER_PORTAL);
        out.putFloat(OFFSET_NETHER_PORTAL, portal.getU0())
                .putFloat(OFFSET_NETHER_PORTAL + 4, portal.getV0())
                .putFloat(OFFSET_NETHER_PORTAL + 8, portal.getU1() - portal.getU0())
                .putFloat(OFFSET_NETHER_PORTAL + 12, portal.getV1() - portal.getV0());

        out.putFloat(OFFSET_CAMERA_FRACTION, (float) Mth.frac(camera.x))
                .putFloat(OFFSET_CAMERA_FRACTION + 4, (float) Mth.frac(camera.y))
                .putFloat(OFFSET_CAMERA_FRACTION + 8, (float) Mth.frac(camera.z));
    }

    private void writeGlint(ByteBuffer out) {
        var options = Minecraft.getInstance().gameRenderer.gameRenderState().optionsRenderState;
        long millis = (long) (Util.getMillis() * options.glintSpeed * GLINT_TIME_SCALE);
        int itemTexture = this.register(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM);
        int armorTexture = this.register(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR);
        // Out of slots, the white texture would cover everything enchanted in plain white.
        boolean hasTextures = itemTexture != TextureTable.WHITE && armorTexture != TextureTable.WHITE;

        out.putFloat(OFFSET_GLINT_STRENGTH, hasTextures ? (float) options.glintStrength : 0)
                .putFloat(OFFSET_GLINT, -(float) (millis % GLINT_PERIOD_U_MS) / GLINT_PERIOD_U_MS)
                .putFloat(OFFSET_GLINT + 4, (float) (millis % GLINT_PERIOD_V_MS) / GLINT_PERIOD_V_MS)
                .putInt(OFFSET_GLINT + 8, itemTexture)
                .putInt(OFFSET_GLINT + 12, armorTexture);
    }

    private int register(Identifier id) {
        var texture = Minecraft.getInstance().getTextureManager().getTexture(id);
        return this.textures.register(((VulkanGpuTextureView) texture.getTextureView()).vkImageView(),
                ((VulkanGpuSampler) texture.getSampler()).vkSampler());
    }

    /** Returns how many slots the shaders have to look at. */
    private int writeLights(ByteBuffer out, Vec3 camera) {
        var slots = this.lights.slots();
        int count = 0;
        for (int slot = 0; slot < slots.length; slot++) {
            int offset = OFFSET_LIGHTS + slot * LIGHT_BYTES;
            EntityLights.Light light = slots[slot];
            if (light == null) {
                out.putFloat(offset + 28, 0);
                continue;
            }

            light.position().subtract(camera).toVector3f().get(offset, out);
            out.putFloat(offset + 12, light.radius());
            light.radiance().get(offset + 16, out);
            out.putFloat(offset + 28, light.range());
            count = slot + 1;
        }
        return count;
    }

    @Override
    public void close() {
        for (VkBufferAlloc buffer : this.buffers) {
            buffer.close();
        }
    }
}
