package com.synsenetwork.sunflower.client.mixin.blaze3d.vertex;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.renderer.chunk.SectionMesh;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.Map;

/** Each terrain layer owns separate heaps. Grow them in smaller steps without limiting a single large mesh. */
@Mixin(UberGpuBuffer.class)
public abstract class UberGpuBufferMixin {
    @Shadow
    @Final
    private int bufferUsage;
    @Shadow
    @Final
    private int alignSize;

    @ModifyArg(method = "uploadStagedAllocations", index = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/UberGpuBuffer$UberGpuBufferHeap;<init>"
                    + "(JLcom/mojang/renderpearl/api/device/GpuDevice;ILjava/lang/String;)V"))
    private long sunflower$sizeTerrainHeap(long original, @Local Map.Entry<?, ?> entry, @Local long allocationSize) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (!(entry.getKey() instanceof SectionMesh) || renderer == null || !renderer.isEnabled()) {
            return original;
        }

        // TLSF allows for alignment even when allocating the first slice in an empty heap.
        long size = this.bufferUsage == GpuBuffer.USAGE_INDEX
                ? SectionGeometry.INDEX_HEAP_BYTES : SectionGeometry.VERTEX_HEAP_BYTES;
        return allocationSize + this.alignSize <= size ? Math.min(original, size) : original;
    }
}
