package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.sugar.Local;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.StagedSectionMesh;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.util.Util;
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
 * Tells the scene which section meshes are in use, and keeps vanilla from putting outdated ones to use, see
 * {@link StagedSectionMesh}. That goes on with Sunflower off, so that none are left when it is switched on. Mesh
 * workers call these too.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin implements StagedSectionMesh.Holder {
    @Shadow
    @Final
    SectionRenderDispatcher this$0;

    @Unique
    private final StagedSectionMesh sunflower$staged = new StagedSectionMesh(this::releaseSectionMesh);

    @Shadow
    protected abstract void releaseSectionMesh(SectionMesh mesh);

    @Shadow
    public abstract long getSectionNode();

    @Override
    public boolean sunflower$outdateMeshes(long startedNs) {
        this.this$0.lock();
        try {
            return this.sunflower$staged.outdate(startedNs);
        } finally {
            this.this$0.unlock();
        }
    }

    @Inject(method = "addSectionBuffersToUberBuffer", at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/locks/ReentrantLock;lock()V", shift = At.Shift.AFTER))
    private void sunflower$stageMesh(ChunkSectionLayer layer, CompiledSectionMesh mesh,
                                     @Nullable ByteBuffer vertices, @Nullable ByteBuffer indices,
                                     CallbackInfoReturnable<Boolean> cir) {
        boolean isSortedAgain = vertices == null;
        if (!isSortedAgain) {
            this.sunflower$staged.stage(mesh);
        }
    }

    /** The section moves. */
    @Inject(method = "reset", at = @At(value = "INVOKE",
            target = "Ljava/util/concurrent/locks/ReentrantLock;lock()V", shift = At.Shift.AFTER))
    private void sunflower$dropStagedMesh(CallbackInfo ci, @Local SectionMesh mesh) {
        this.sunflower$staged.outdate(Util.getNanos());

        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (mesh != CompiledSectionMesh.UNCOMPILED && renderer != null && renderer.isEnabled()) {
            renderer.scene.sections.sectionLeft(this.getSectionNode());
        }
    }

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void sunflower$meshSet(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        this.sunflower$staged.meshSet(mesh);

        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        SectionRenderDispatcher.RenderSection section = (SectionRenderDispatcher.RenderSection) (Object) this;
        renderer.scene.sections.meshSet(this.this$0, section, mesh, cir.getReturnValue());
        // Also for empty meshes: the last torch of a section may just have been broken.
        renderer.scene.lights.sectionChanged(section.getSectionNode());
    }

    @Inject(method = "releaseSectionMesh", at = @At("HEAD"))
    private void sunflower$meshReleased(SectionMesh mesh, CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        renderer.scene.sections.meshReleased(mesh);
    }
}
