package com.synsenetwork.sunflower.client.vulkan.pipeline;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * A compute shader with two descriptor sets: set 0 is shared between pipelines, with one per frame in flight, and set 1
 * is its own. A {@link #standalone} one has only its own, as set 0. The shader entry point is {@code main}.
 */
public final class ComputePipeline implements AutoCloseable {
    private static final int WORKGROUP_SIZE = 8;

    /** {@code null} for a {@link #standalone} one. */
    private final @Nullable DescriptorSets shared;
    private final long layout;
    private final ShaderPipelines.Pipeline pipeline;
    public final PassDescriptors descriptors;
    private boolean closed;

    /** @param shared set 0, which has to outlive this pipeline */
    public ComputePipeline(SunflowerVulkanContext ctx, String shader, DescriptorSets shared,
                           DescriptorSets.Binding... bindings) {
        this(ctx, shader, shared, 0, false, bindings);
    }

    /** One that also takes push constants, for what differs between dispatches of the same frame. */
    public static ComputePipeline withPushConstants(SunflowerVulkanContext ctx, String shader, DescriptorSets shared,
                                                    int pushConstantBytes, DescriptorSets.Binding... bindings) {
        return new ComputePipeline(ctx, shader, shared, pushConstantBytes, false, bindings);
    }

    /** One that few frames need. It is compiled when the first of them dispatches it, which then waits for it. */
    public static ComputePipeline onFirstUse(SunflowerVulkanContext ctx, String shader, DescriptorSets shared,
                                             DescriptorSets.Binding... bindings) {
        return new ComputePipeline(ctx, shader, shared, 0, true, bindings);
    }

    /**
     * One without set 0, for what also runs where no world is drawn, as in the menu. It takes push constants in its
     * place, and is compiled on first use.
     */
    public static ComputePipeline standalone(SunflowerVulkanContext ctx, String shader, int pushConstantBytes,
                                             DescriptorSets.Binding... bindings) {
        return new ComputePipeline(ctx, shader, null, pushConstantBytes, true, bindings);
    }

    private ComputePipeline(SunflowerVulkanContext ctx, String shader, @Nullable DescriptorSets shared,
                            int pushConstantBytes, boolean onFirstUse, DescriptorSets.Binding[] bindings) {
        this.shared = shared;
        this.descriptors = new PassDescriptors(ctx, VK12.VK_SHADER_STAGE_COMPUTE_BIT, bindings);
        try {
            long[] setLayouts = shared == null
                    ? new long[]{this.descriptors.layout}
                    : new long[]{shared.layout, this.descriptors.layout};
            this.layout = ctx.createPipelineLayout(
                    shader, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes, setLayouts);
            this.pipeline = ctx.pipelines.register(shader, this.layout,
                    code -> ctx.createComputePipeline(shader, code, this.layout), onFirstUse);
        } catch (RuntimeException e) {
            this.descriptors.close();
            throw e;
        }
    }

    /** Dispatches enough 8x8 workgroups to cover the given image dimensions, with {@link #descriptors} as they are. */
    public void dispatch(VkCommandBuffer cb, int frame, int width, int height) {
        this.dispatch(cb, frame, width, height, 1);
    }

    /** The same for a 3D image, with workgroups for each of its slices. */
    public void dispatch(VkCommandBuffer cb, int frame, int width, int height, int depth) {
        VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline.handle());
        this.shared.bind(cb, frame, this.layout);
        this.descriptors.push(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.layout, 1);
        this.dispatchGroups(cb, width, height, depth);
    }

    /** The same for one made {@link #withPushConstants}, with all of them. */
    public void dispatch(VkCommandBuffer cb, int frame, int width, int height, int[] pushConstants) {
        VK12.vkCmdPushConstants(cb, this.layout, VK12.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushConstants);
        this.dispatch(cb, frame, width, height, 1);
    }

    /** The same for a {@link #standalone} one, with all of its push constants. */
    public void dispatch(VkCommandBuffer cb, int width, int height, int[] pushConstants) {
        VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline.handle());
        VK12.vkCmdPushConstants(cb, this.layout, VK12.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushConstants);
        this.descriptors.push(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.layout, 0);
        this.dispatchGroups(cb, width, height, 1);
    }

    private void dispatchGroups(VkCommandBuffer cb, int width, int height, int depth) {
        int groupsX = (width + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE;
        int groupsY = (height + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE;
        VK12.vkCmdDispatch(cb, groupsX, groupsY, depth);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pipeline.close();
        this.descriptors.close();
    }
}
