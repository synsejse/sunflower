package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells the scene which section meshes are in use. Mesh workers call these too. */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin {
    @Shadow
    @Final
    SectionRenderDispatcher this$0;

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void sunflower$meshSet(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        renderer.sections().meshSet(this.this$0,
                (SectionRenderDispatcher.RenderSection) (Object) this, mesh, cir.getReturnValue());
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
