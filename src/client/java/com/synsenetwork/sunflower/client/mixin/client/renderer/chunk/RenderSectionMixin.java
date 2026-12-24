package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

/**
 * Tells the scene which section meshes are in use, and keeps vanilla from putting outdated ones to use. Mesh workers
 * call these too.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin {
    @Shadow
    @Final
    SectionRenderDispatcher this$0;

    /** Finished, but not in use before its upload at the end of the frame. The dispatcher's lock guards it. */
    @Unique
    private @Nullable CompiledSectionMesh sunflower$staged;

    @Shadow
    protected abstract void releaseSectionMesh(SectionMesh mesh);

    /** Of two meshes in the same upload, vanilla may put the older one to use last. */
    @Inject(method = "addSectionBuffersToUberBuffer", at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/locks/ReentrantLock;lock()V", shift = At.Shift.AFTER))
    private void sunflower$meshStaged(ChunkSectionLayer layer, CompiledSectionMesh mesh,
                                      @Nullable ByteBuffer vertices, @Nullable ByteBuffer indices,
                                      CallbackInfoReturnable<Boolean> cir) {
        CompiledSectionMesh other = this.sunflower$staged;
        boolean isSortedAgain = vertices == null;
        if (isSortedAgain || other == mesh) {
            return;
        }

        boolean isNewer = other == null || other.getCompileTaskStartTime() < mesh.getCompileTaskStartTime();
        this.sunflower$staged = isNewer ? mesh : other;
        if (other != null) {
            this.releaseSectionMesh(isNewer ? other : mesh);
        }
    }

    /** Vanilla forgets about it when the section moves, and would show it at the new place. */
    @Inject(method = "reset", at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/locks/ReentrantLock;lock()V", shift = At.Shift.AFTER))
    private void sunflower$dropStagedMesh(CallbackInfo ci) {
        if (this.sunflower$staged != null) {
            this.releaseSectionMesh(this.sunflower$staged);
            this.sunflower$staged = null;
        }
    }

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void sunflower$meshSet(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        if (mesh == this.sunflower$staged) {
            this.sunflower$staged = null;
        }

        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        SectionRenderDispatcher.RenderSection section = (SectionRenderDispatcher.RenderSection) (Object) this;
        renderer.sections().meshSet(this.this$0, section, mesh, cir.getReturnValue());
        // Also for empty meshes: the last torch of a section may just have been broken.
        renderer.lights().sectionChanged(section.getSectionNode());
    }

    @Inject(method = "releaseSectionMesh", at = @At("HEAD"))
    private void sunflower$meshReleased(SectionMesh mesh, CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        renderer.sections().meshReleased(mesh);
    }
}
