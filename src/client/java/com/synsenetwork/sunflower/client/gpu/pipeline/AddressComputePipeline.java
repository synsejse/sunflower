package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import org.lwjgl.vulkan.VK12;


/**
 * A compute shader without descriptors. It finds its buffers through the device addresses in its push constants, which
 * suits many small dispatches. The shader entry point is {@code main}.
 */
public final class AddressComputePipeline implements AutoCloseable {
    private final PushConstants pushConstants;
    private final ShaderPipelines.Pipeline pipeline;
    private boolean closed;

    /** @param pushConstantBytes at most 128, which is all that Vulkan guarantees */
    public AddressComputePipeline(Gpu gpu, String shader, int pushConstantBytes) {
        long layout = gpu.createPipelineLayout(shader, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes);
        this.pushConstants = new PushConstants(layout, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes);
        this.pipeline = gpu.pipelines.register(shader, layout,
                code -> gpu.createComputePipeline(shader, code, layout), false);
    }

    public void bind(GpuCommands commands) {
        VK12.vkCmdBindPipeline(commands.buffer, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline.handle());
    }

    /** Dispatches workgroups in one dimension. The pipeline must be bound. */
    public void dispatch(GpuCommands commands, ShaderStruct pushConstants, int groupCount) {
        this.pushConstants.push(commands, pushConstants);
        VK12.vkCmdDispatch(commands.buffer, groupCount, 1, 1);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pipeline.close();
    }
}
