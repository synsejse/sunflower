package com.synsenetwork.sunflower.client.mixin.client.gui.components.debug;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.gui.components.debug.DebugEntrySystemSpecs;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Appends VRAM, BLAS compaction, and RT buffer telemetry directly under the GPU driver line in F3. */
@Mixin(DebugEntrySystemSpecs.class)
public abstract class DebugEntrySystemSpecsMixin {
    @Shadow
    @Final
    private static Identifier GROUP;

    @Inject(method = "display", at = @At("TAIL"))
    private void sunflower$appendGpuMemory(DebugScreenDisplayer displayer, @Nullable Level level,
                                           @Nullable LevelChunk clientChunk, @Nullable LevelChunk serverChunk,
                                           CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (renderer == null || !(config.debugOverview || config.debugPerformance || config.debugMemory)) {
            return;
        }

        displayer.addToGroup(GROUP, renderer.stats().formatDebugLines(config));
    }
}
