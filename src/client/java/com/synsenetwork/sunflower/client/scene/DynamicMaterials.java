package com.synsenetwork.sunflower.client.scene;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.mixin.RenderSetupAccessor;
import com.synsenetwork.sunflower.client.mixin.RenderTypeAccessor;
import com.synsenetwork.sunflower.client.mixin.TextureBindingAccessor;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.joml.Matrix4f;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Translates vanilla's render types into materials and puts their textures into the frame's texture table. */
final class DynamicMaterials {
    /** Overlay passes over geometry that is captured anyway, and the depth-only water mask inside boats. */
    private static final Set<RenderPipeline> UNTRACED_PIPELINES = Set.of(
            RenderPipelines.GLINT, RenderPipelines.WATER_MASK, RenderPipelines.OIT_WATER_MASK,
            RenderPipelines.CRUMBLING, RenderPipelines.ENTITY_SHADOW);

    /** The sampler's name in vanilla's shaders. */
    private static final String MAIN_TEXTURE = "Sampler0";
    private static final int WHITE = 0xFFFFFFFF;
    /** The end portal's only attribute is its position; its starfield comes from a shader that isn't traced. */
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

    DynamicMaterials(TextureTable textures, MaterialClassifier classifier) {
        this.textures = textures;
        this.classifier = classifier;
    }

    void beginFrame() {
        this.byRenderType.clear();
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
        var texture = Minecraft.getInstance().getTextureManager().getTexture(layer.textureAtlasLocation());
        int textureIndex = this.register(texture.getTextureView(), texture.getSampler());
        return new DynamicMaterial(textureIndex,
                layer.translucent() ? ChunkSectionLayer.TRANSLUCENT : ChunkSectionLayer.CUTOUT,
                DynamicMaterial.FLAG_DYNAMIC | DynamicMaterial.FLAG_TWO_SIDED, PrimitiveTopology.QUADS,
                WHITE, FIXED_NORMAL_UP, 0, 0, MaterialClassifier.UNKNOWN);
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
        int flags = DynamicMaterial.FLAG_DYNAMIC;
        if (!pipeline.isCull()) {
            flags |= DynamicMaterial.FLAG_TWO_SIDED;
        }
        if (!setupFields.sunflower$useLightmap()) {
            flags |= DynamicMaterial.FLAG_UNLIT;
        }
        if (this.isAdditive(pipeline)) {
            flags |= DynamicMaterial.FLAG_ADDITIVE | DynamicMaterial.FLAG_UNLIT;
        }

        ChunkSectionLayer layer = ChunkSectionLayer.SOLID;
        if (renderType.hasBlending() && !renderType.forceSolidModelPhase()) {
            layer = ChunkSectionLayer.TRANSLUCENT;
        } else if (renderType.hasBlending() || pipeline.getShaderDefines().values().containsKey("ALPHA_CUTOUT")) {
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

        // --- Milestone #4 ---
        var binding = setupFields.sunflower$textures().get(MAIN_TEXTURE);
        int surface = binding != null
                ? this.classifier.equipment(((TextureBindingAccessor) binding).sunflower$location())
                : MaterialClassifier.UNKNOWN;
        // ---

        boolean hasTexture = renderType.format().contains("UV0");
        return new DynamicMaterial(hasTexture ? this.registerTexture(setup) : TextureTable.WHITE, layer, flags,
                pipeline.getPrimitiveTopology(), renderType.format().contains("Color") ? WHITE : PORTAL_COLOR, 0,
                uOffset, vOffset, surface);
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
    private int registerTexture(RenderSetup setup) {
        Minecraft minecraft = Minecraft.getInstance();
        var prepared = setup.prepareTextures(minecraft.getTextureManager(), RenderSystem.getSamplerCache(),
                minecraft.gameRenderer.overlayTexture().getTextureView(), minecraft.gameRenderer.lightmap());
        for (PreparedRenderType.Texture texture : prepared) {
            if (texture.name().equals(MAIN_TEXTURE)) {
                return this.register(texture.textureView(), texture.sampler());
            }
        }
        return TextureTable.WHITE;
    }

    private int register(GpuTextureView view, GpuSampler sampler) {
        if (!(view instanceof VulkanGpuTextureView vulkanView)
                || !(sampler instanceof VulkanGpuSampler vulkanSampler)) {
            return TextureTable.WHITE;
        }

        return this.textures.register(vulkanView.vkImageView(), vulkanSampler.vkSampler());
    }
}
