package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/**
 * The push constants of a pipeline: one struct, for what differs between dispatches of the same frame.
 *
 * @param stages    the shaders that read them
 * @param sizeBytes 0 for none
 */
record PushConstants(long layout, int stages, int sizeBytes) {
    private static final int ALIGNMENT = 16;

    /** All of them, as Vulkan leaves undefined what nothing has set. */
    void push(GpuCommands commands, ShaderStruct struct) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer bytes = stack.malloc(ALIGNMENT, this.sizeBytes);
            Std140Writer out = new Std140Writer(bytes);
            struct.write(out);
            out.checkSize(struct, this.sizeBytes);
            VK12.vkCmdPushConstants(commands.buffer, this.layout, this.stages, 0, bytes);
        }
    }
}
