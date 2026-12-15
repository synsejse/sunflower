package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.SectionCompileScheduler;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin {
    @Shadow
    @Final
    private Minecraft minecraft;
    @Shadow
    @Final
    private LevelRenderer levelRenderer;
    @Shadow
    @Final
    private LevelRenderState levelRenderState;
    @Shadow
    private ClientLevel level;
    @Shadow
    private SectionUpdateTracker sectionUpdateTracker;

    @Unique
    private final SectionCompileScheduler sunflower$scheduler = new SectionCompileScheduler();

    @Inject(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"))
    private void sunflower$compileHiddenSections(DeltaTracker deltaTracker, Camera camera, float partialTicks,
                                                 CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        var dispatcher = this.levelRenderer.sectionRenderDispatcher();
        if (renderer == null || !renderer.isEnabled() || this.sectionUpdateTracker == null || dispatcher == null) {
            return;
        }

        this.sunflower$scheduler.schedule(this.level, this.sectionUpdateTracker, SectionPos.of(camera.position()),
                this.minecraft.options.getEffectiveRenderDistance(), dispatcher.getCompileQueueSize(),
                this.levelRenderState);
    }
}
