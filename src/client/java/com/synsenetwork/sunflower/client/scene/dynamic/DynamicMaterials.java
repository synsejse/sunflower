package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.synsenetwork.sunflower.client.mixin.client.renderer.rendertype.RenderSetupAccessor;
import com.synsenetwork.sunflower.client.mixin.client.renderer.rendertype.RenderTypeAccessor;
import com.synsenetwork.sunflower.client.mixin.client.renderer.rendertype.TextureBindingAccessor;
import com.synsenetwork.sunflower.client.scene.GeometryFlags;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Translates vanilla's render types into materials and puts their textures into the frame's texture table. */
public final class DynamicMaterials implements AutoCloseable {
    /** Takes the place of {@code OPAQUE} for drops of water, unlike any layer of vanilla's to stay apart from them. */
    public static final SingleQuadParticle.Layer WATER_DROPS = new SingleQuadParticle.Layer(true,
            TextureAtlas.LOCATION_PARTICLES, RenderPipelines.OPAQUE_PARTICLE);

    /** Overlay passes over geometry that is captured anyway. */
    private static final Set<RenderPipeline> UNTRACED_PIPELINES = Set.of(
            RenderPipelines.GLINT, RenderPipelines.CRUMBLING, RenderPipelines.ENTITY_SHADOW);

    private static final Set<RenderPipeline> END_PORTAL_PIPELINES =
            Set.of(RenderPipelines.END_PORTAL, RenderPipelines.END_GATEWAY);
    private static final Set<RenderPipeline> WATER_MASK_PIPELINES =
            Set.of(RenderPipelines.WATER_MASK, RenderPipelines.OIT_WATER_MASK);
    // GLINT_* in entity_effects.slang.
    private static final int NO_GLINT = 0;
    private static final int GLINT_ITEM = 1;
    private static final int GLINT_ENTITY = 2;
    private static final int GLINT_ARMOR = 3;

    // The samplers' names in vanilla's shaders.
    private static final String MAIN_TEXTURE = "Sampler0";
    private static final String DISSOLVE_MASK = "DissolveMaskSampler";
    private static final int WHITE = 0xFFFFFFFF;
    /** The end portal's only attribute is its position. This is for when {@code portals.slang} leaves it alone. */
    private static final int PORTAL_COLOR = 0xFF0C2A30;
    /**
     * Particles turn to the camera, so light them like something round instead: from above, whatever the view. The
     * last byte tells {@code terrain.slang} not to turn this normal towards the viewer.
     */
    private static final int FIXED_NORMAL_UP = 127 << 8 | 127 << 24;

    private final TextureTable textures;
    private final MaterialClassifier classifier;
    /** Valid for one frame, like the texture slots. {@code null} values are render types that aren't traced. */
    private final Map<RenderType, DynamicMaterial> byRenderType = new IdentityHashMap<>();
    /** Of the only thing that vanilla dissolves, as long as it does. */
    private @Nullable DissolvedTexture dyingDragon;
    private boolean isDragonDying;
    private final BannerTextures banners = new BannerTextures();

    DynamicMaterials(TextureTable textures, MaterialClassifier classifier) {
        this.textures = textures;
        this.classifier = classifier;
    }

    void beginFrame() {
        this.byRenderType.clear();
        this.banners.beginFrame();
        if (!this.isDragonDying) {
            this.closeDragon();
        }
        this.isDragonDying = false;
    }

    /** @param remaining the alpha that vanilla draws the dragon with, which stands for how much of it is left */
    DynamicMaterial dissolving(RenderType renderType, int remaining) {
        if (this.dyingDragon == null) {
            this.dyingDragon = new DissolvedTexture(
                    this.textureOf(renderType, MAIN_TEXTURE), this.textureOf(renderType, DISSOLVE_MASK));
        }
        this.isDragonDying = true;
        return this.painted(renderType, this.dyingDragon.at(remaining));
    }

    /** The dyed cloth of a banner or the front of a shield, with all of its patterns. */
    DynamicMaterial patterned(SpriteGetter sprites, boolean isBanner, DyeColor baseColor,
                              BannerPatternLayers patterns) {
        return this.painted(RenderTypes.bannerPattern(Sheets.BANNER_SHEET),
                this.banners.of(sprites, isBanner, baseColor, patterns)).withLayer(ChunkSectionLayer.CUTOUT);
    }

    /** The material of a render type, with a texture of our own in place of vanilla's. */
    private DynamicMaterial painted(RenderType renderType, DynamicTexture texture) {
        return this.of(renderType)
                .withTexture(this.textures.register(texture.getTextureView(), texture.getSampler()));
    }

    private Identifier textureOf(RenderType renderType, String sampler) {
        RenderSetup setup = ((RenderTypeAccessor) renderType).sunflower$setup();
        Object binding = ((RenderSetupAccessor) (Object) setup).sunflower$textures().get(sampler);
        return ((TextureBindingAccessor) binding).sunflower$location();
    }

    /** Returns {@code null} if rays should not see anything of this type. */
    DynamicMaterial of(RenderType renderType) {
        if (this.byRenderType.containsKey(renderType)) {
            return this.byRenderType.get(renderType);
        }

        DynamicMaterial material = this.translate(renderType);
        this.byRenderType.put(renderType, material);
        return material;
    }

    DynamicMaterial of(SingleQuadParticle.Layer layer) {
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(layer.textureAtlasLocation());
        int textureIndex = this.textures.register(texture.getTextureView(), texture.getSampler());
        int flags = GeometryFlags.DYNAMIC | GeometryFlags.TWO_SIDED;
        if (layer.equals(WATER_DROPS)) {
            // Their color comes with the light in it.
            flags |= GeometryFlags.WATER_DROP | GeometryFlags.UNLIT;
        }
        return new DynamicMaterial(textureIndex,
                layer.translucent() ? ChunkSectionLayer.TRANSLUCENT : ChunkSectionLayer.CUTOUT,
                flags, PrimitiveTopology.QUADS,
                WHITE, FIXED_NORMAL_UP, 0, 0, SurfaceMaterial.UNKNOWN, NO_GLINT, false);
    }

    private DynamicMaterial translate(RenderType renderType) {
        RenderPipeline pipeline = renderType.pipeline();
        boolean hasTriangles = switch (pipeline.getPrimitiveTopology()) {
            case QUADS, TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN -> true;
            default -> false;
        };
        if (!hasTriangles || renderType.isOutline() || UNTRACED_PIPELINES.contains(pipeline)) {
            return null;
        }

        RenderSetup setup = ((RenderTypeAccessor) renderType).sunflower$setup();
        RenderSetupAccessor setupFields = (RenderSetupAccessor) (Object) setup;
        int flags = GeometryFlags.DYNAMIC;
        if (!pipeline.isCull()) {
            flags |= GeometryFlags.TWO_SIDED;
        }
        if (!setupFields.sunflower$useLightmap()) {
            flags |= GeometryFlags.UNLIT;
        }
        if (this.isAdditive(pipeline)) {
            flags |= GeometryFlags.ADDITIVE | GeometryFlags.UNLIT;
        }
        if (pipeline == RenderPipelines.LIGHTNING) {
            flags |= GeometryFlags.LIGHTNING;
        }

        ChunkSectionLayer layer = ChunkSectionLayer.SOLID;
        if (renderType.hasBlending()) {
            layer = ChunkSectionLayer.TRANSLUCENT;
        } else if (pipeline.getShaderDefines().values().containsKey("ALPHA_CUTOUT")) {
            layer = ChunkSectionLayer.CUTOUT;
        }

        if (WATER_MASK_PIPELINES.contains(pipeline)) {
            flags |= GeometryFlags.WATER_MASK | GeometryFlags.TWO_SIDED;
            layer = ChunkSectionLayer.TRANSLUCENT;
        }
        if (END_PORTAL_PIPELINES.contains(pipeline)) {
            // Vanilla's own sky texture comes first, the stars second.
            return new DynamicMaterial(this.registerTexture(setup, "Sampler1"), layer,
                    flags | GeometryFlags.END_PORTAL, pipeline.getPrimitiveTopology(), PORTAL_COLOR, 0, 0, 0,
                    SurfaceMaterial.UNKNOWN, NO_GLINT, true);
        }

        if (layer == ChunkSectionLayer.SOLID && !setupFields.sunflower$useLightmap()) {
            // Solid geometry stops all rays by itself, but light passes through a beacon's beam.
            layer = ChunkSectionLayer.CUTOUT;
        }

        float uOffset = 0;
        float vOffset = 0;
        // The other transforms move the enchantment glint, not the texture itself.
        if (setupFields.sunflower$textureTransform() instanceof TextureTransform.OffsetTextureTransform offset) {
            Matrix4f matrix = offset.createMatrix();
            uOffset = matrix.m30();
            vOffset = matrix.m31();
        }

        Object binding = setupFields.sunflower$textures().get(MAIN_TEXTURE);
        SurfaceMaterial surface = binding != null
                ? this.classifier.equipment(((TextureBindingAccessor) binding).sunflower$location())
                : SurfaceMaterial.UNKNOWN;

        boolean hasTexture = renderType.format().contains("UV0");
        int textureIndex = hasTexture ? this.registerTexture(setup, MAIN_TEXTURE) : TextureTable.WHITE;
        return new DynamicMaterial(textureIndex, layer, flags, pipeline.getPrimitiveTopology(),
                WHITE, 0, uOffset, vOffset, surface,
                this.glintOf(renderType), pipeline.getShaderDefines().flags().contains("NO_OVERLAY"));
    }

    /** Which glint a type has or, for the passes that only add one, gives to what lies below. */
    int glintOf(RenderType renderType) {
        RenderSetup setup = ((RenderTypeAccessor) renderType).sunflower$setup();
        TextureTransform transform = ((RenderSetupAccessor) (Object) setup).sunflower$textureTransform();
        if (transform == TextureTransform.GLINT_TEXTURING) {
            return GLINT_ITEM;
        }
        if (transform == TextureTransform.ENTITY_GLINT_TEXTURING) {
            return GLINT_ENTITY;
        }
        return transform == TextureTransform.ARMOR_ENTITY_GLINT_TEXTURING ? GLINT_ARMOR : NO_GLINT;
    }

    private boolean isAdditive(RenderPipeline pipeline) {
        for (ColorTargetState target : pipeline.getColorTargetStates()) {
            Optional<BlendFunction> blend = target != null ? target.blendFunction() : Optional.empty();
            if (blend.isPresent()
                    && (blend.get().equals(BlendFunction.ADDITIVE) || blend.get().equals(BlendFunction.LIGHTNING))) {
                return true;
            }
        }
        return false;
    }

    /** Looks the texture up as vanilla's own draw would, short of writing that draw's uniforms. */
    private int registerTexture(RenderSetup setup, String sampler) {
        Minecraft minecraft = Minecraft.getInstance();
        List<PreparedRenderType.Texture> prepared = setup.prepareTextures(minecraft.getTextureManager(),
                RenderSystem.getSamplerCache(), minecraft.gameRenderer.overlayTexture().getTextureView(),
                minecraft.gameRenderer.lightmap());
        for (PreparedRenderType.Texture texture : prepared) {
            if (texture.name().equals(sampler)) {
                return this.textures.register(texture.textureView(), texture.sampler());
            }
        }
        return TextureTable.WHITE;
    }

    private void closeDragon() {
        if (this.dyingDragon != null) {
            this.dyingDragon.close();
            this.dyingDragon = null;
        }
    }

    @Override
    public void close() {
        this.closeDragon();
        this.banners.close();
    }
}
