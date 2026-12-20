package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * The material of every quad in a section BLAS, 16 bits each. {@code loadMaterial} in {@code terrain.slang} reads it.
 * The face map of the BLAS's {@link GreedyMesh} follows the IDs of all layers. Device-local, written once through
 * the frame's {@link SectionUpload}. A layer with only one material keeps it in the geometry record instead.
 */
final class SectionMaterialBuffer implements AutoCloseable {
    private final @Nullable SunflowerBuffer buffer;
    private final SurfaceMaterial[] shared;
    private final long[] layerAddresses;

    /** 0 for a BLAS none of whose faces are joined. */
    final long faceMapAddress;

    SectionMaterialBuffer(SunflowerVulkanContext ctx, SectionUpload upload, List<SectionGeometry.Layer> layers,
                          SectionMaterials materials, @Nullable GreedyMesh greedy) {
        this.shared = new SurfaceMaterial[layers.size()];
        this.layerAddresses = new long[layers.size()];
        long idBytes = 0;
        for (int i = 0; i < layers.size(); i++) {
            SectionGeometry.Layer layer = layers.get(i);
            this.shared[i] = materials.sharedMaterial(layer);
            if (this.shared[i] == null) {
                idBytes += this.paddedBytes(layer);
            }
        }

        if (idBytes == 0 && greedy == null) {
            this.buffer = null;
            this.faceMapAddress = 0;
            return;
        }

        long sizeBytes = idBytes + (greedy != null ? greedy.sizeBytes() : 0);
        this.buffer = SunflowerBuffer.deviceLocal(ctx, "section materials", sizeBytes,
                VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        this.faceMapAddress = greedy != null ? this.buffer.address + idBytes : 0;

        ByteBuffer out = upload.copyTo(this.buffer);
        for (int i = 0; i < layers.size(); i++) {
            if (this.shared[i] != null) {
                continue;
            }
            SectionGeometry.Layer layer = layers.get(i);
            this.layerAddresses[i] = this.buffer.address + out.position();
            int end = out.position() + this.paddedBytes(layer);
            for (int quad = 0; quad < layer.quadCount(); quad++) {
                out.putChar((char) materials.id(layer.layer(), layer.firstQuad() + quad));
            }
            out.position(end);
        }
        if (greedy != null) {
            greedy.write(out);
        }
    }

    /** Shaders read two IDs at once, so every layer starts at a whole word. */
    private int paddedBytes(SectionGeometry.Layer layer) {
        return Math.ceilDiv(layer.quadCount() * SectionMaterials.ID_BYTES, Integer.BYTES) * Integer.BYTES;
    }

    SurfaceMaterial material(int layer) {
        return this.shared[layer] != null ? this.shared[layer] : SurfaceMaterial.UNKNOWN;
    }

    long layerAddress(int layer) {
        return this.layerAddresses[layer];
    }

    long sizeBytes() {
        return this.buffer != null ? this.buffer.sizeBytes : 0;
    }

    @Override
    public void close() {
        if (this.buffer != null) {
            this.buffer.close();
        }
    }
}
