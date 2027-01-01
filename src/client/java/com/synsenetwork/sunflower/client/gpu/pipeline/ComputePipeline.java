package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

/**
 * A compute shader with two descriptor sets: set 0 is shared between pipelines, with one per frame in flight, and set 1
 * is its own. A {@link #standalone} one has only its own, as set 0. The shader entry point is {@code main}.
 */
public final class ComputePipeline implements AutoCloseable {
    private static final int WORKGROUP_SIZE = 8;

    /** {@code null} for a {@link #standalone} one. */
    private final @Nullable DescriptorSets shared;
    private final long layout;
    private final PushConstants pushConstants;
    private final ShaderPipelines.Pipeline pipeline;
    public final PassDescriptors descriptors;
    private boolean closed;

    /** @param shared set 0, which has to outlive this pipeline */
    public ComputePipeline(Gpu gpu, String shader, DescriptorSets shared,
                           Binding... bindings) {
        this(gpu, shader, shared, 0, false, bindings);
    }

    /** One that also takes push constants, for what differs between dispatches of the same frame. */
    public static ComputePipeline withPushConstants(Gpu gpu, String shader, DescriptorSets shared,
                                                    int pushConstantBytes, Binding... bindings) {
        return new ComputePipeline(gpu, shader, shared, pushConstantBytes, false, bindings);
    }

    /** One that few frames need. It is compiled when the first of them dispatches it, which then waits for it. */
    public static ComputePipeline onFirstUse(Gpu gpu, String shader, DescriptorSets shared,
                                             Binding... bindings) {
        return new ComputePipeline(gpu, shader, shared, 0, true, bindings);
    }

    /**
     * One without set 0, for what also runs where no world is drawn, as in the menu. It takes push constants in its
     * place, and is compiled on first use.
     */
    public static ComputePipeline standalone(Gpu gpu, String shader, int pushConstantBytes,
                                             Binding... bindings) {
        return new ComputePipeline(gpu, shader, null, pushConstantBytes, true, bindings);
    }

    private ComputePipeline(Gpu gpu, String shader, @Nullable DescriptorSets shared,
                            int pushConstantBytes, boolean onFirstUse, Binding[] bindings) {
        this.shared = shared;
        this.descriptors = new PassDescriptors(gpu, VK12.VK_SHADER_STAGE_COMPUTE_BIT, bindings);
        try {
            long[] setLayouts = shared == null
                    ? new long[]{this.descriptors.layout}
                    : new long[]{shared.layout, this.descriptors.layout};
            this.layout = gpu.createPipelineLayout(
                    shader, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes, setLayouts);
            this.pushConstants = new PushConstants(this.layout, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes);
            this.pipeline = gpu.pipelines.register(shader, this.layout,
                    code -> gpu.createComputePipeline(shader, code, this.layout), onFirstUse);
        } catch (RuntimeException e) {
            this.descriptors.close();
            throw e;
        }
    }

    /** Dispatches enough 8x8 workgroups to cover the given image dimensions, with {@link #descriptors} as they are. */
    public void dispatch(GpuCommands commands, int width, int height) {
        this.dispatch(commands, width, height, 1);
    }

    /** The same for a 3D image, with workgroups for each of its slices. */
    public void dispatch(GpuCommands commands, int width, int height, int depth) {
        VK12.vkCmdBindPipeline(commands.buffer, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline.handle());
        int ownSet = 0;
        if (this.shared != null) {
            this.shared.bind(commands, this.layout);
            ownSet = 1;
        }
        this.descriptors.push(commands, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.layout, ownSet);

        int groupsX = Math.ceilDiv(width, WORKGROUP_SIZE);
        int groupsY = Math.ceilDiv(height, WORKGROUP_SIZE);
        VK12.vkCmdDispatch(commands.buffer, groupsX, groupsY, depth);
    }

    /** The same for one made {@link #withPushConstants} or {@link #standalone}, with all of its push constants. */
    public void dispatch(GpuCommands commands, int width, int height, ShaderStruct pushConstants) {
        this.pushConstants.push(commands, pushConstants);
        this.dispatch(commands, width, height, 1);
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
