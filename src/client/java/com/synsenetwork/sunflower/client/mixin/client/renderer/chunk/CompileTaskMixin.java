package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.synsenetwork.sunflower.client.scene.section.StagedSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Meshes without layers need no upload, so they overtake those that wait for one. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
public abstract class CompileTaskMixin {
    @Shadow
    @Final
    private long startTimeNs;

    /** Returns the mesh that vanilla releases afterwards. */
    @WrapOperation(method = "doTask", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;"
                    + "setSectionMesh(Lnet/minecraft/client/renderer/chunk/SectionMesh;)"
                    + "Lnet/minecraft/client/renderer/chunk/SectionMesh;"))
    private SectionMesh sunflower$setMeshWithoutLayers(SectionRenderDispatcher.RenderSection section, SectionMesh mesh,
                                                       Operation<SectionMesh> original) {
        boolean isNewest = ((StagedSectionMesh.Holder) section).sunflower$outdateMeshes(this.startTimeNs);
        return isNewest ? original.call(section, mesh) : mesh;
    }
}
