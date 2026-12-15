package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/** Loads what the {@code compileShaders} Gradle task built. */
final class Shaders {
    /** Set in development, so that a reload sees newly compiled files instead of the ones on the classpath. */
    private static final String SHADER_DIR = System.getProperty("sunflower.shaderDir");

    private Shaders() {
    }

    /** Creates the module of {@code src/client/shaders/<name>.slang}; the caller destroys it. */
    static long createModule(VkContext ctx, String name) {
        byte[] spirv = read(name + ".spv");
        ByteBuffer code = MemoryUtil.memAlloc(spirv.length).put(spirv).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pModule = stack.mallocLong(1);
            ctx.check(VK12.vkCreateShaderModule(ctx.vkDevice(),
                    VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, pModule),
                    "Failed to create shader module " + name);
            return pModule.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private static byte[] read(String file) {
        try {
            if (SHADER_DIR != null && Files.exists(Path.of(SHADER_DIR, file))) {
                return Files.readAllBytes(Path.of(SHADER_DIR, file));
            }

            try (InputStream in = Shaders.class.getResourceAsStream("/assets/sunflower/shaders/" + file)) {
                if (in == null) {
                    throw new IOException("No compiled shader " + file);
                }
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
