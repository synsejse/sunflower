package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * The material of every quad in a section BLAS, 16 bits each. {@code loadMaterial} in {@code terrain.slang} reads it.
 */
final class SectionMaterialBuffer implements AutoCloseable {
    private final SunflowerBuffer buffer;
    private final long[] layerAddresses;

    SectionMaterialBuffer(SunflowerVulkanContext ctx, List<SectionGeometry.Layer> layers, SectionMaterials materials) {
        long sizeBytes = layers.stream().mapToLong(this::paddedBytes).sum();
        this.buffer = SunflowerBuffer.hostVisible(
                ctx, "section materials", sizeBytes, VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
        this.layerAddresses = new long[layers.size()];

        ByteBuffer out = this.buffer.mapped();
        for (int i = 0; i < layers.size(); i++) {
            SectionGeometry.Layer layer = layers.get(i);
            this.layerAddresses[i] = this.buffer.address + out.position();
            int end = out.position() + this.paddedBytes(layer);
            for (int quad = 0; quad < layer.quadCount(); quad++) {
                out.putChar((char) materials.id(layer.layer(), layer.firstQuad() + quad));
            }
            out.position(end);
        }
    }

    /** Shaders read two IDs at once, so every layer starts at a whole word. */
    private int paddedBytes(SectionGeometry.Layer layer) {
        return Math.ceilDiv(layer.quadCount() * SectionMaterials.ID_BYTES, Integer.BYTES) * Integer.BYTES;
    }

    long layerAddress(int layer) {
        return this.layerAddresses[layer];
    }

    long sizeBytes() {
        return this.buffer.sizeBytes;
    }

    @Override
    public void close() {
        this.buffer.close();
    }
}
