package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.scene.light.EntityLights;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.vulkan.VK12;

/**
 * The uniform buffer {@code SceneEffects} of {@code scene_effects.slang}: portals, the enchantment glint, and the
 * lights of entities. Apart from {@link FrameUniforms}, as only the passes that trace need it.
 */
public final class SceneEffects implements AutoCloseable {
    /** Of {@code SceneEffects}: 32 bytes for each light after the rest. */
    private static final int SIZE_BYTES = 64 + EntityLights.SLOTS * 32;

    // TextureTransform.setupGlintTexturing's speeds.
    private static final double GLINT_TIME_SCALE = 8;
    private static final long GLINT_PERIOD_U_MS = 110_000;
    private static final long GLINT_PERIOD_V_MS = 30_000;

    private static final Identifier NETHER_PORTAL = Identifier.withDefaultNamespace("block/nether_portal");

    private final TextureTable textures;
    private final EntityLights lights;
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];

    public SceneEffects(SunflowerVulkanContext ctx, TextureTable textures, EntityLights lights) {
        this.textures = textures;
        this.lights = lights;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = SunflowerBuffer.hostVisible(ctx, "scene effects", SIZE_BYTES,
                    VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    public SunflowerBuffer buffer(int frame) {
        return this.buffers[frame];
    }

    /** Also registers the glint's textures, so it has to come before the texture table is written. */
    public void write(int frame, Vec3 camera) {
        Std140Writer out = new Std140Writer(this.buffers[frame].mapped());
        EntityLights.Light[] lights = this.lights.slots();
        int lightCount = lights.length;
        while (lightCount > 0 && lights[lightCount - 1] == null) {
            lightCount--;
        }

        Minecraft minecraft = Minecraft.getInstance();
        OptionsRenderState options = minecraft.gameRenderer.gameRenderState().optionsRenderState;
        int itemTexture = this.textures.register(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM);
        int armorTexture = this.textures.register(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR);
        // Out of slots, the white texture would cover everything enchanted in plain white.
        boolean hasGlint = itemTexture != TextureTable.WHITE && armorTexture != TextureTable.WHITE;
        out.put(lightCount)
                .put(hasGlint ? (float) options.glintStrength : 0F)
                .put(itemTexture)
                .put(armorTexture);

        @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
        TextureAtlas atlas = (TextureAtlas) minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        TextureAtlasSprite portal = atlas.getSprite(NETHER_PORTAL);
        out.put(portal.getU0()).put(portal.getV0())
                .put(portal.getU1() - portal.getU0()).put(portal.getV1() - portal.getV0());

        out.put(new Vec3(Mth.frac(camera.x), Mth.frac(camera.y), Mth.frac(camera.z)));
        long millis = (long) (Util.getMillis() * options.glintSpeed * GLINT_TIME_SCALE);
        out.put(-(float) (millis % GLINT_PERIOD_U_MS) / GLINT_PERIOD_U_MS,
                (float) (millis % GLINT_PERIOD_V_MS) / GLINT_PERIOD_V_MS);

        for (EntityLights.Light light : lights) {
            if (light == null) {
                out.put(Vec3.ZERO).put(0F).put(Vec3.ZERO).put(0F);
                continue;
            }

            out.put(light.position().subtract(camera)).put(light.radius());
            out.put(light.radiance()).put(light.range());
        }
    }

    @Override
    public void close() {
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
