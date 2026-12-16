package com.synsenetwork.sunflower.client.vulkan.pipeline;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.nio.ByteBuffer;

/** A shader's SPIR-V, which pipelines take directly, without a {@code VkShaderModule}. */
public final class ShaderCode implements AutoCloseable {
    private final ByteBuffer code;
    private final VkShaderModuleCreateInfo info;

    public ShaderCode(byte[] spirv) {
        this.code = MemoryUtil.memAlloc(spirv.length).put(spirv).flip();
        this.info = VkShaderModuleCreateInfo.calloc().sType$Default().pCode(this.code);
    }

    /** Puts the code into a pipeline's stage. It has to stay open until the pipeline exists. */
    public void describe(VkPipelineShaderStageCreateInfo stage) {
        stage.pNext(this.info);
    }

    @Override
    public void close() {
        this.info.free();
        MemoryUtil.memFree(this.code);
    }
}
