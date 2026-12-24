package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.framegen.FrameGenerator;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.vulkan.VramStats;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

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
        FabricLoader loader = FabricLoader.getInstance();
        DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
        VramStats memory = this.stats.vram();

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

        // Without a traced frame there is only what the settings ask for.
        FrameStatus traced = this.renderer.isEnabled() && inWorld ? frame : null;
        String upscalingIssue = traced != null ? this.upscalingIssue(traced) : null;
        String generationIssue = traced != null ? this.generationIssue(traced) : null;

        this.heading("Rendering");
        this.line("Renderer", state);
        this.line("Display output", this.renderer.hdr().display.status());
        this.line("Distant terrain", this.renderer.distantTerrain().status());
        if (traced != null) {
            this.line("Resolution", traced.resolution());
            this.line("Frame rate", traced.rate());
        }
        if (traced != null && traced.view() != DebugView.NONE) {
            this.line("Debug view", traced.view().getDisplayName().getString());
        }

        String upscaling = this.config.upscaler.getDisplayName().getString() + " "
                + this.config.upscaling.getDisplayName().getString();
        String generation = this.config.frameGenerator.getDisplayName().getString();
        this.line("Upscaling",
                this.config.upscaling == UpscalingMode.OFF ? "Off" : this.orIssue(upscaling, upscalingIssue));
        this.line("Frame generation",
                this.config.frameGeneration ? this.orIssue(generation, generationIssue) : "Off");
        if (traced != null && this.config.frameGeneration && generationIssue == null) {
            FramePresenter.Stats pacing = this.stats.generation();
            this.line("Pacing", String.format(Locale.ROOT, "%dx, %.0f presents/s, %.2f ms off pace, %d late/s",
                    pacing.multiplier(), pacing.shownPerSecond(), pacing.offPaceMs(), pacing.lateFrames()));
        }

        if (traced != null && this.config.frameWarp) {
            this.line("Frame warp", this.stats.warp().active()
                    ? "Active (+" + this.stats.warp().overscanPercent() + "%)"
                    : "Idle");
        } else if (traced != null) {
            this.line("Frame warp", "Off");
        }
        this.line("NRD", nrd);
    }

    private String orIssue(String wanted, @Nullable String issue) {
        return issue == null ? wanted : wanted + ", not running (" + issue + ")";
    }

    /** @return why a frame was traced as large as it is shown although the settings ask for less, if so */
    private @Nullable String upscalingIssue(FrameStatus traced) {
        if (this.config.upscaling == UpscalingMode.OFF || traced.upscaler() != null) {
            return null;
        }
        if (traced.view().bufferView() != DebugView.NONE) {
            return "debug view";
        }

        String reason = this.renderer.upscaler().whyNot(this.config.upscaler);
        return reason != null ? reason : "waiting for a traced frame";
    }

    /** @return why no frames are generated: the device, then the swapchain, then only that none came yet */
    private @Nullable String generationIssue(FrameStatus traced) {
        if (!this.config.frameGeneration) {
            return null;
        }
        if (traced.view() != DebugView.NONE) {
            return "debug view";
        }

        String reason = this.renderer.frameGenerator().whyNot(this.config.frameGenerator);
        if (reason == null) {
            reason = this.renderer.framePresenter().presentationIssue();
        }
        return reason != null || traced.generator() != null ? reason : "waiting for a generated frame";
    }

    private void appendSupport(String dlssSdk) {
        this.heading("Upscaling support");
        for (UpscalerKind kind : UpscalerKind.values()) {
            this.line(kind.getDisplayName().getString(), this.renderer.upscaler().status(kind));
        }

        this.heading("Frame generation support");
        for (FrameGeneratorKind kind : FrameGeneratorKind.values()) {
            FrameGenerator generator = this.renderer.frameGenerator();
            String multiplier = generator.isAvailable(kind) ? ", up to " + (generator.maxPictures(kind) + 1) + "x" : "";
            this.line(kind.getDisplayName().getString(), generator.status(kind) + multiplier);
        }
        this.line("Packaged DLSS SDK", dlssSdk);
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
