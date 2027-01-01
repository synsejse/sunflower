package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.data.EntityLight;
import com.synsenetwork.sunflower.client.data.SceneEffects;
import com.synsenetwork.sunflower.client.data.SceneEffects.Sprite;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.scene.light.EntityLights;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/** Fills in {@link SceneEffects}. Apart from {@link FrameUniforms}, as only the passes that trace need them. */
public final class EffectUniforms implements AutoCloseable {
    // TextureTransform.setupGlintTexturing's speeds.
    private static final double GLINT_TIME_SCALE = 8;
    private static final long GLINT_PERIOD_U_MS = 110_000;
    private static final long GLINT_PERIOD_V_MS = 30_000;

    private static final Identifier NETHER_PORTAL = Identifier.withDefaultNamespace("block/nether_portal");

    private final TextureTable textures;
    private final EntityLights lights;
    private final FrameBuffers buffers;

    public EffectUniforms(Gpu gpu, TextureTable textures, EntityLights lights) {
        this.textures = textures;
        this.lights = lights;
        this.buffers = new FrameBuffers(gpu, "scene effects", SceneEffects.SIZE_BYTES, BufferUse.UNIFORMS);
    }

    public SunflowerBuffer buffer() {
        return this.buffers.get();
    }

    /**
     * Also registers the glint's textures, so it has to come before the texture table is written.
     *
     * @param timeMs of {@link Util#getMillis}, which moves the glint
     */
    public void write(Vec3 camera, long timeMs) {
        Minecraft minecraft = Minecraft.getInstance();
        OptionsRenderState options = minecraft.gameRenderer.gameRenderState().optionsRenderState;
        int itemTexture = this.textures.register(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM);
        int armorTexture = this.textures.register(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR);
        // Out of slots, the white texture would cover everything enchanted in plain white.
        boolean hasGlint = itemTexture != TextureTable.WHITE && armorTexture != TextureTable.WHITE;
        long millis = (long) (timeMs * options.glintSpeed * GLINT_TIME_SCALE);

        @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
        TextureAtlas atlas = (TextureAtlas) minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        TextureAtlasSprite portal = atlas.getSprite(NETHER_PORTAL);
        Sprite portalSprite = new Sprite(portal.getU0(), portal.getV0(),
                portal.getU1() - portal.getU0(), portal.getV1() - portal.getV0());

        EntityLight[] lights = Arrays.stream(this.lights.slots())
                .map(light -> light != null ? light.relativeTo(camera) : null)
                .toArray(EntityLight[]::new);
        this.buffers.write(new SceneEffects(hasGlint ? (float) options.glintStrength : 0, itemTexture, armorTexture,
                portalSprite, new Vec3(Mth.frac(camera.x), Mth.frac(camera.y), Mth.frac(camera.z)),
                -(float) (millis % GLINT_PERIOD_U_MS) / GLINT_PERIOD_U_MS,
                (float) (millis % GLINT_PERIOD_V_MS) / GLINT_PERIOD_V_MS, lights));
    }

    @Override
    public void close() {
        this.buffers.close();
    }
}
