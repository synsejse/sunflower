package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DepthWriter;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

/**
 * Traces the world into vanilla's main target, colour and depth, before vanilla draws what stays its own. Lives from
 * client start to client stop; render thread only, except for {@link #isEnabled} and the queue of {@link #sections}.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static SunflowerRenderer instance;
    private static volatile boolean enabled;

    private final VkContext ctx = new VkContext();
    private final SectionBlasManager sections = new SectionBlasManager(this.ctx);
    private final TlasBuilder tlas = new TlasBuilder(this.ctx);
    private final VkBufferAlloc[] uniforms = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    private final Matrix4f projection = new Matrix4f();
    private ComputePipeline primarySun;
    private DepthWriter depthWriter;
    private VkImageAlloc color;
    private VkImageAlloc depth;
    private int frame;

    private SunflowerRenderer() {
        this.primarySun = this.createPrimarySun();
        this.depthWriter = new DepthWriter(this.ctx);
        for (int i = 0; i < this.uniforms.length; i++) {
            this.uniforms[i] = VkBufferAlloc.hostVisible(this.ctx, "frame uniforms", FrameUniforms.SIZE,
                    VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    public static void start() {
        instance = new SunflowerRenderer();
        enabled = SunflowerConfig.get().enabled;
    }

    /** Keeps the instance, because mesh workers may still be about to add to its queue. */
    public static void stop() {
        enabled = false;
        if (instance != null) {
            instance.close();
        }
    }

    /** Whether sections are meshed for ray tracing. Any thread. */
    public static boolean isEnabled() {
        return enabled;
    }

    /** Whether this frame is traced. Not for panoramas: six views in one submission would share a frame's buffers. */
    public static boolean isActive() {
        return enabled && !Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState
                .cameraRenderState.isPanoramicMode;
    }

    /** Only while {@link #isEnabled}. */
    public static SectionBlasManager sections() {
        return instance.sections;
    }

    public static void releaseScene() {
        if (instance != null) {
            instance.sections.clear();
        }
    }

    public static void setProjection(Matrix4fc projection) {
        if (instance != null) {
            instance.projection.set(projection);
        }
    }

    /** Switches between ray tracing and vanilla, persisting the choice and remeshing terrain. */
    public static void toggle(Minecraft minecraft) {
        SunflowerConfig.get().enabled = !enabled;
        SunflowerConfig.save();
        applyConfig(minecraft);
    }

    /** Applies config changes that affect meshing or scene state. */
    public static void applyConfig(Minecraft minecraft) {
        boolean desired = SunflowerConfig.get().enabled;
        if (desired == enabled) {
            return;
        }

        releaseScene();
        enabled = desired;
        if (minecraft.levelExtractor != null) {
            minecraft.levelExtractor.allChanged();
        }
    }

    /** Picks up recompiled shaders. Keeps the current ones if the new ones don't load. */
    public static boolean reloadShaders() {
        return instance.reload();
    }

    /** Traces the frame, called outside any render pass once vanilla cleared its target. */
    public static void render(RenderTarget target, LevelRenderState state) {
        if (isActive()) {
            instance.trace(target, state);
        }
    }

    private ComputePipeline createPrimarySun() {
        return new ComputePipeline(this.ctx, "primary_sun", 0,
                VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR,
                VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
    }

    private boolean reload() {
        ComputePipeline newPrimarySun;
        DepthWriter newDepthWriter;
        try {
            newPrimarySun = this.createPrimarySun();
            newDepthWriter = new DepthWriter(this.ctx);
        } catch (RuntimeException e) {
            Sunflower.LOGGER.error("Keeping the current shaders", e);
            return false;
        }
        this.primarySun.close();
        this.depthWriter.close();
        this.primarySun = newPrimarySun;
        this.depthWriter = newDepthWriter;
        return true;
    }

    private void trace(RenderTarget target, LevelRenderState state) {
        this.frame = (this.frame + 1) % VkContext.FRAMES_IN_FLIGHT;
        this.resize(target.width, target.height);
        FrameUniforms.write(this.uniforms[this.frame].mapped(), this.projection, state, target.width, target.height);

        this.ctx.runTransient(cb -> {
            var camera = state.cameraRenderState.pos;
            this.sections.update(cb, camera);
            VkContext.memoryBarrier(cb);
            this.tlas.build(cb, this.frame, this.sections, camera);
            VkContext.memoryBarrier(cb);

            this.bindResources();
            this.primarySun.dispatch(cb, this.frame, target.width, target.height);
            VkContext.memoryBarrier(cb);

            this.copyColor(cb, ((VulkanGpuTexture) target.getColorTexture()).vkImage());
            this.depthWriter.write(cb, this.frame, this.depth,
                    ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView());
        });
    }

    private void resize(int width, int height) {
        if (this.color != null && this.color.width == width && this.color.height == height) {
            return;
        }
        this.closeImages();
        this.color = new VkImageAlloc(this.ctx, "traced colour", VK12.VK_FORMAT_R8G8B8A8_UNORM, width, height,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        this.depth = new VkImageAlloc(this.ctx, "traced depth", VK12.VK_FORMAT_R32_SFLOAT, width, height,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT);
    }

    /** Every frame, because the TLAS, the atlas and the images may be new ones. */
    @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
    private void bindResources() {
        var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);
        var descriptors = this.primarySun.descriptors;
        descriptors.buffer(this.frame, 0, this.uniforms[this.frame]);
        descriptors.accelerationStructure(this.frame, 1, this.tlas.structure(this.frame));
        descriptors.buffer(this.frame, 2, this.tlas.records(this.frame));
        descriptors.image(this.frame, 3, ((VulkanGpuTextureView) atlas.getTextureView()).vkImageView(),
                ((VulkanGpuSampler) sampler).vkSampler());
        descriptors.image(this.frame, 4, this.color.view, 0);
        descriptors.image(this.frame, 5, this.depth.view, 0);
    }

    private void copyColor(VkCommandBuffer cb, long targetImage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.extent().set(this.color.width, this.color.height, 1);
            VK12.vkCmdCopyImage(cb, this.color.handle, VK12.VK_IMAGE_LAYOUT_GENERAL,
                    targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
        }
    }

    private void closeImages() {
        if (this.color != null) {
            this.color.close();
            this.depth.close();
        }
    }

    @Override
    public void close() {
        this.sections.close();
        this.tlas.close();
        this.primarySun.close();
        this.depthWriter.close();
        this.closeImages();
        for (VkBufferAlloc buffer : this.uniforms) {
            buffer.close();
        }
    }
}
