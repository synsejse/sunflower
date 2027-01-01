package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.client.gpu.VramStats;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Tells the player in the corner of the screen when something that the settings ask for can't run or has failed, such
 * as the upscaler of another vendor after a change of graphics cards. Otherwise only the settings and the log say so.
 * Also tells of full graphics memory, which only shows as a low frame rate.
 */
public final class ProblemNotices {
    private static final long DISPLAY_MS = 12_000;
    public static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(DISPLAY_MS);

    /** How long the memory has to stay full, as loading a world can need more for a moment. */
    private static final long FULL_MEMORY_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final double BYTES_PER_GIB = 1 << 30;

    /** One notice for each problem is enough until the game exits. */
    private final Set<Component> told = new HashSet<>();
    /** {@code System.nanoTime()} when the graphics memory last sufficed. */
    private long memorySufficedAt = System.nanoTime();

    /** Render thread only. */
    public void tick(Minecraft minecraft, SunflowerRenderer renderer) {
        // Before the first traced frame, nothing has been loaded that could have failed.
        if (renderer.currentFrame() == null) {
            this.memorySufficedAt = System.nanoTime();
            return;
        }

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (config.upscaling != UpscalingMode.OFF) {
            this.tell(minecraft, Component.translatable("sunflower.problem.upscaler", config.upscaler.getDisplayName()),
                    renderer.picture.upscaler.whyNot(config.upscaler));
        }
        if (config.generatedFrames > 0) {
            String reason = renderer.output.frameGenerator.whyNot(config.frameGenerator);
            this.tell(minecraft,
                    Component.translatable("sunflower.problem.frame_generator", config.frameGenerator.getDisplayName()),
                    reason != null ? reason : renderer.output.framePresenter.whyNot());
        }
        if (config.distantTerrain) {
            this.tell(minecraft, Component.translatable("sunflower.problem.distant_terrain"),
                    renderer.scene.distantTerrain.whyNot());
        }
        this.tell(minecraft, Component.translatable("sunflower.problem.denoiser"), renderer.light.denoisers.whyNot());
        this.checkMemory(minecraft, renderer.stats().vram());
    }

    private void checkMemory(Minecraft minecraft, VramStats vram) {
        long now = System.nanoTime();
        if (!vram.isFull()) {
            this.memorySufficedAt = now;
        } else if (now - this.memorySufficedAt > FULL_MEMORY_NANOS) {
            this.tell(minecraft, Component.translatable("sunflower.problem.memory"),
                    Component.translatable("sunflower.problem.memory.advice", this.formatGib(vram.usageBytes()),
                            this.formatGib(vram.budgetBytes())));
        }
    }

    private String formatGib(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / BYTES_PER_GIB);
    }

    /** @param reason {@code null} if there is no problem */
    private void tell(Minecraft minecraft, Component problem, @Nullable String reason) {
        if (reason != null) {
            this.tell(minecraft, problem, Component.translatable("sunflower.problem.reason", reason));
        }
    }

    private void tell(Minecraft minecraft, Component problem, Component explanation) {
        if (this.told.add(problem)) {
            SystemToast.add(minecraft.gui.toastManager(), TOAST, problem, explanation);
        }
    }
}
