package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.Locale;

/**
 * What the device and the vendor libraries can do, and what the renderer does with them right now, as text for
 * {@code DeviceReportScreen}. One snapshot, made on the render thread. Nothing else asks every vendor library for
 * its state.
 */
public final class DeviceReport {
    private static final long MIB = 1024 * 1024;

    private final SunflowerRenderer renderer;
    private final SunflowerConfig config = SunflowerConfig.HANDLER.instance();
    private final RendererStats stats;
    private final MutableComponent text = Component.empty();

    DeviceReport(SunflowerRenderer renderer, String apiVersion, String nrd, String dlssSdk) {
        this.renderer = renderer;
        this.stats = renderer.stats();

        this.appendSystem(apiVersion);
        this.appendRendering(nrd);
        this.appendSupport(dlssSdk);
    }

    public Component text() {
        return this.text;
    }

    /** The text without the folders of the player, which the errors of a library that did not load can name. */
    public String shareable() {
        String gameFolder = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().toString();
        return this.text.getString()
                .replace(gameFolder, "<game>")
                .replace(System.getProperty("user.home"), "<home>");
    }

    private void appendSystem(String apiVersion) {
        var loader = FabricLoader.getInstance();
        var device = RenderSystem.getDevice().getDeviceInfo();
        var memory = this.stats.vram();

        this.heading("System");
        this.line("Sunflower", loader.getModContainer(Sunflower.MOD_ID).orElseThrow().getMetadata()
                .getVersion().getFriendlyString());
        this.line("Minecraft", loader.getModContainer("minecraft").orElseThrow().getMetadata()
                .getVersion().getFriendlyString());
        this.line("Platform", System.getProperty("os.name") + " " + System.getProperty("os.arch")
                + ", Java " + Runtime.version());
        this.line("GPU", device.name());
        this.line("Driver", device.driverInfo().lines().findFirst().orElse("Unknown"));
        this.line("Vulkan", apiVersion);

        this.line("Device memory", memory.totalBytes() / MIB + " MiB");
        if (memory.osBudget()) {
            this.line("VRAM usage / budget",
                    memory.usageBytes() / MIB + " / " + memory.budgetBytes() / MIB + " MiB");
        }
        this.line("VMA allocations", memory.vmaAllocatedBytes() / MIB + " MiB");
        this.line("Sunflower tracked", this.stats.totalSunflowerBytes() / MIB + " MiB");
    }

    private void appendRendering(String nrd) {
        FrameStatus frame = this.renderer.currentFrame();
        boolean inWorld = Minecraft.getInstance().level != null;
        String state;
        if (!this.renderer.isEnabled()) {
            state = "Off";
        } else if (!inWorld) {
            state = "No world open";
        } else if (!this.renderer.isActive()) {
            state = "Paused during panorama capture";
        } else {
            state = frame == null ? "Starting" : "Active";
        }

        this.heading("Rendering");
        this.line("Renderer", state);
        this.line("Upscaling requested", this.config.upscaling == UpscalingMode.OFF
                ? "Off"
                : this.config.upscaler.getDisplayName().getString() + " "
                        + this.config.upscaling.getDisplayName().getString());
        this.line("Generation requested", this.config.frameGeneration
                ? this.config.frameGenerator.getDisplayName().getString()
                : "Off");
        this.line("NRD", nrd);

        if (!this.renderer.isEnabled() || !inWorld || frame == null) {
            return;
        }

        String warp = "Off";
        if (this.config.frameWarp) {
            warp = this.stats.warp().active() ? "Active (+" + this.stats.warp().overscanPercent() + "%)" : "Idle";
        }
        this.line("Trace to display", frame.resolution());
        this.line("Processing", frame.processing());
        this.line("Frame rate", frame.rate());
        this.line("Frame warp", warp);

        if (frame.view() != DebugView.NONE) {
            this.line("Debug view", "Bypasses upscaling, frame warp and generation");
            return;
        }

        if (this.config.upscaling != UpscalingMode.OFF && frame.upscaler() == null) {
            String reason = this.renderer.upscaler().whyNot(this.config.upscaler);
            this.line("Native fallback", reason != null ? reason : "Waiting for the next traced frame");
        }
        if (this.config.frameGeneration) {
            this.appendGeneration(frame);
        }
    }

    /** Says why no frames are generated, which is the device, then the swapchain, then only that none came yet. */
    private void appendGeneration(FrameStatus frame) {
        String reason = this.renderer.frameGenerator().whyNot(this.config.frameGenerator);
        if (reason == null) {
            reason = this.renderer.framePresenter().presentationIssue();
        }
        if (reason != null || frame.generator() == null) {
            this.line("Generation inactive", reason != null ? reason : "Waiting for a generated frame");
            return;
        }

        var generation = this.stats.generation();
        this.line("Generation active", frame.generator().getDisplayName().getString());
        this.line("Pacing", String.format(Locale.ROOT, "%.0f presents/s, %.2f ms midpoint error, %d late/s",
                generation.shownPerSecond(), generation.offPaceMs(), generation.lateFrames()));
    }

    private void appendSupport(String dlssSdk) {
        this.heading("Upscaling support");
        for (UpscalerKind kind : UpscalerKind.values()) {
            this.line(kind.getDisplayName().getString(), this.renderer.upscaler().status(kind));
        }

        this.heading("Frame generation support");
        for (FrameGeneratorKind kind : FrameGeneratorKind.values()) {
            this.line(kind.getDisplayName().getString(), this.renderer.frameGenerator().status(kind));
        }
        this.line("Packaged DLSS SDK", dlssSdk);

        this.text.append(Component.literal("\nAvailable means the library and device checks passed. "
                + "Rendering can still fail when creating a context or presenting a frame.")
                .withStyle(ChatFormatting.GRAY));
    }

    private void heading(String title) {
        if (!this.text.getSiblings().isEmpty()) {
            this.text.append("\n");
        }
        this.text.append(Component.literal(title + "\n").withStyle(ChatFormatting.YELLOW));
    }

    private void line(String label, String value) {
        this.text.append(Component.literal(label + ": ").withStyle(ChatFormatting.GRAY));
        this.text.append(value + "\n");
    }
}
