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

/** A single render-thread snapshot. Only an explicit report checks all the vendor libraries. */
public final class DeviceReport {
    private static final long MIB = 1024 * 1024;
    private final MutableComponent text = Component.empty();

    DeviceReport(SunflowerRenderer renderer, String apiVersion, String nrd, String sdk) {
        var loader = FabricLoader.getInstance();
        var device = RenderSystem.getDevice().getDeviceInfo();
        var stats = renderer.stats();
        var memory = stats.vram();
        var config = SunflowerConfig.HANDLER.instance();
        var frame = renderer.currentFrame();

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
            this.line("VRAM usage / budget", memory.usageBytes() / MIB + " / " + memory.budgetBytes() / MIB + " MiB");
        }
        this.line("VMA allocations", memory.vmaAllocatedBytes() / MIB + " MiB");
        this.line("Sunflower tracked", stats.totalSunflowerBytes() / MIB + " MiB");

        this.heading("Rendering");
        boolean inWorld = Minecraft.getInstance().level != null;
        this.line("Renderer", !renderer.isEnabled() ? "Off" : !inWorld ? "No world open"
                : !renderer.isActive() ? "Paused during panorama capture" : frame == null ? "Starting" : "Active");
        this.line("Upscaling requested", config.upscaling == UpscalingMode.OFF ? "Off"
                : config.upscaler.getDisplayName().getString() + " " + config.upscaling.getDisplayName().getString());
        this.line("Generation requested", config.frameGeneration ? config.frameGenerator.getDisplayName().getString() : "Off");
        this.line("NRD", nrd);
        if (renderer.isEnabled() && inWorld && frame != null) {
            this.line("Trace to display", frame.resolution());
            this.line("Processing", frame.processing());
            this.line("Frame rate", frame.rate());
            this.line("Frame warp", !config.frameWarp ? "Off" : stats.warp().active()
                    ? "Active (+" + stats.warp().overscanPercent() + "%)" : "Idle");
            if (frame.view() != DebugView.NONE) {
                this.line("Debug view", "Bypasses upscaling, frame warp and generation");
            } else {
                if (config.upscaling != UpscalingMode.OFF && frame.upscaler() == null) {
                    String reason = renderer.upscaler().whyNot(config.upscaler);
                    this.line("Native fallback", reason != null ? reason : "Waiting for the next traced frame");
                }
                if (config.frameGeneration) {
                    String reason = renderer.frameGenerator().whyNot(config.frameGenerator);
                    if (reason == null) {
                        reason = renderer.framePresenter().presentationIssue();
                    }
                    if (reason != null || frame.generator() == null) {
                        this.line("Generation inactive", reason != null ? reason : "Waiting for a generated frame");
                    } else {
                        this.line("Generation active", frame.generator().getDisplayName().getString());
                        this.line("Pacing", String.format(Locale.ROOT, "%.0f presents/s, %.2f ms midpoint error, %d late/s",
                                stats.generation().shownPerSecond(), stats.generation().offPaceMs(),
                                stats.generation().lateFrames()));
                    }
                }
            }
        }

        this.heading("Upscaling support");
        for (var kind : UpscalerKind.values()) {
            this.line(kind.getDisplayName().getString(), renderer.upscaler().status(kind));
        }
        this.heading("Frame generation support");
        for (var kind : FrameGeneratorKind.values()) {
            this.line(kind.getDisplayName().getString(), renderer.frameGenerator().status(kind));
        }
        this.line("Packaged DLSS SDK", sdk);
        this.text.append(Component.literal("\nAvailable means the library and device checks passed. "
                + "Rendering can still fail when creating a context or presenting a frame.").withStyle(ChatFormatting.GRAY));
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

    public Component text() {
        return this.text;
    }

    /** Native load errors can include the player's installation path. */
    public String shareable() {
        var folder = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().toString();
        return this.text.getString().replace(folder, "<game>").replace(System.getProperty("user.home"), "<home>");
    }
}
