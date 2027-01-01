package com.synsenetwork.sunflower.client.gpu.memory;

/**
 * A struct that shaders read too, in a uniform buffer or as push constants. The package {@code data} holds those of our
 * own shaders, each under the same name as in Slang.
 */
public interface ShaderStruct {
    /**
     * Writes all members in the order that Slang declares them in. In a uniform buffer, that includes the padding at
     * the end.
     */
    void write(Std140Writer out);
}
