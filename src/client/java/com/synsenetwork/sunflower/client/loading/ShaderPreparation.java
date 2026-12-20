package com.synsenetwork.sunflower.client.loading;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ShaderPipelines;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.util.ARGB;
import net.minecraft.util.Unit;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Holds Minecraft's loading screen until the renderer's pipelines are compiled, and writes how far they are under its
 * bar. They compile on workers beside vanilla's loading ({@link ShaderPipelines}), so the screen only waits for them
 * where they take longer, as on the first start or after a driver update, when the pipeline cache is empty. Only the
 * first reload waits: the renderer compiles nothing for later ones.
 *
 * <p>Render thread, except for the futures of the reload.
 */
public final class ShaderPreparation implements PreparableReloadListener {
    public static final Identifier ID = Sunflower.id("shader_preparation");
    /** Where vanilla puts the middle of the bar, as a share of the screen's height. */
    private static final double BAR_CENTER = 0.8325;
    /** Half of the bar's height, in GUI pixels, as vanilla draws it. */
    private static final int BAR_HALF_HEIGHT = 5;
    /** Between the bar and the line under it, in GUI pixels. */
    private static final int LINE_GAP = 6;
    private static final int LINE_COLOR = ARGB.white(1.0F);

    private final CompletableFuture<Void> compiled = new CompletableFuture<>();
    /** {@code null} until the renderer has registered its pipelines. */
    private @Nullable ShaderPipelines pipelines;
    /** Whether the listeners before this one have finished, the fonts and languages that the line needs among them. */
    private volatile boolean textReady;

    /** Takes the compiles that the renderer has started. */
    public void track(ShaderPipelines pipelines) {
        this.pipelines = pipelines;
        pipelines.compiled().thenRun(() -> this.compiled.complete(null));
    }

    @Override
    public CompletableFuture<Void> reload(SharedState state, Executor taskExecutor, PreparationBarrier barrier,
                                          Executor reloadExecutor) {
        // After the barrier, so that every listener before this one finishes meanwhile.
        return barrier.wait(Unit.INSTANCE).thenCompose(unit -> {
            this.textReady = true;
            return this.compiled;
        });
    }

    /** Whether the loading screen still waits for compiles, or for the renderer to start them. */
    public boolean isWaiting() {
        return !this.compiled.isDone();
    }

    /** What the loading screen's bar shows: whichever of vanilla's loading and the compiles is further behind. */
    public float progress(float vanillaProgress) {
        if (!this.isWaiting()) {
            return vanillaProgress;
        }
        if (this.pipelines == null) {
            return 0;
        }

        int count = this.pipelines.compileCount();
        return Math.min(vanillaProgress, count == 0 ? 1 : (float) this.pipelines.compiledCount() / count);
    }

    /** Writes how many pipelines are compiled under the bar, while the screen waits for them. */
    public void extractLine(GuiGraphicsExtractor graphics, Font font) {
        if (!this.isWaiting() || this.pipelines == null || !this.textReady) {
            return;
        }

        int barCenter = (int) (graphics.guiHeight() * BAR_CENTER);
        Component line = Component.translatable("sunflower.shader_preparation",
                this.pipelines.compiledCount(), this.pipelines.compileCount());
        graphics.centeredText(font, line, graphics.guiWidth() / 2, barCenter + BAR_HALF_HEIGHT + LINE_GAP, LINE_COLOR);
    }
}
