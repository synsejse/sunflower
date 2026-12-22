package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.VideoMode;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.FrameStatus;
import com.synsenetwork.sunflower.client.render.RendererStats;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;

import java.util.Locale;

/** What happens to the finished picture. */
final class PostScenes extends SceneGroup {
    PostScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** F3 has its numbers before it opens, and turning the setting off stops the measuring. */
    void diagnostics() {
        this.configure(config -> {
            config.debugPerformance = true;
            config.debugMemory = true;
        });
        this.context.waitTicks(60);
        RendererStats stats = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats());
        if (stats.frame() == null || stats.frame().intervalMs() <= 0 || stats.timings() == null
                || stats.cacheTakenPercent() == null) {
            throw new AssertionError("No traced frame, GPU timings or cache census while F3 is closed: " + stats);
        }

        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.context.waitTicks(5);
        this.screenshot("diagnostics");
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));

        this.configure(config -> config.debugPerformance = false);
        this.context.waitTicks(15);
        if (this.context.computeOnClient(client -> SunflowerRenderer.instance().stats().timings()) != null) {
            throw new AssertionError("GPU timings are still measured with their setting off");
        }
        this.configure(config -> config.debugPerformance = true);
    }

    /** Every debug view once, so that each one's bindings meet the validation layers. */
    void debugViews() {
        for (DebugView view : DebugView.values()) {
            if (view == DebugView.NONE) {
                continue;
            }

            this.configure(config -> config.debugView = view);
            this.screenshot("debug_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(config -> config.debugView = DebugView.NONE);
    }

    /** Exercise changes at the same size, a smaller traced picture, and full teardown without saving settings. */
    void optionalTargets() {
        SunflowerConfig defaults = new SunflowerConfig();
        this.context.waitTicks(60);
        this.configure(config -> {
            config.tracedHands = false;
            config.hdr = false;
            config.taa = true;
            config.fxaa = true;
            config.frameWarp = false;
        });
        long full = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats().targetBytes());
        // With no hands or HDR, only FXAA needs the scratch image.
        this.configure(config -> config.fxaa = false);
        long withoutFxaa = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats().targetBytes());
        if (withoutFxaa >= full) {
            throw new AssertionError("Disabling the last user of picture scratch did not release it");
        }

        this.configure(config -> config.taa = false);
        RendererStats reduced = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats());
        if (reduced.targetBytes() >= withoutFxaa) {
            throw new AssertionError("Disabling TAA did not free its images");
        }

        this.configure(config -> {
            config.clouds = false;
            config.volumetricLight = false;
            config.coloredLightFog = false;
            config.emissiveLights = false;
        });
        RendererStats inactive = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats());
        if (inactive.targetBytes() >= reduced.targetBytes() || inactive.reservoirBytes() >= reduced.reservoirBytes()) {
            throw new AssertionError("Inactive lighting targets still allocated");
        }
        // Leave the G-buffer and composite passes running with their optional outputs unbound or tiny.
        this.configure(config -> {
            config.diffuseGi = false;
            config.specularReflections = false;
            config.softSunShadows = false;
            config.waterWaves = false;
            config.bloom = false;
        });
        RendererStats minimal = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats());
        if (minimal.targetBytes() >= inactive.targetBytes() || minimal.reservoirBytes() != 0) {
            throw new AssertionError("Disabling waves, indirect light, soft shadows and bloom left targets allocated");
        }
        this.configure(config -> {
            config.tracedHands = defaults.tracedHands;
            config.hdr = defaults.hdr;
            config.diffuseGi = defaults.diffuseGi;
            config.specularReflections = defaults.specularReflections;
            config.softSunShadows = defaults.softSunShadows;
            config.waterWaves = defaults.waterWaves;
            config.bloom = defaults.bloom;
            config.clouds = defaults.clouds;
            config.volumetricLight = defaults.volumetricLight;
            config.coloredLightFog = defaults.coloredLightFog;
            config.emissiveLights = defaults.emissiveLights;
            config.debugView = DebugView.RESTIR_DI;
        });
        this.configure(config -> config.debugView = DebugView.MOTION_REPROJECTION);
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.upscaler = UpscalerKind.FSR_3;
            config.upscaling = UpscalingMode.PERFORMANCE;
        });
        this.configure(config -> {
            config.taa = defaults.taa;
            config.fxaa = defaults.fxaa;
            config.frameWarp = defaults.frameWarp;
            config.upscaler = defaults.upscaler;
            config.upscaling = defaults.upscaling;
        });

        for (boolean enabled : new boolean[]{false, true}) {
            this.context.runOnClient(client -> {
                SunflowerConfig.HANDLER.instance().enabled = enabled;
                SunflowerRenderer.instance().applyConfig(client);
            });
            this.context.waitTicks(20);
            long bytes = this.context.computeOnClient(client -> SunflowerRenderer.instance().stats().targetBytes());
            if (enabled != (bytes > 0)) {
                throw new AssertionError("Unexpected target memory after toggling ray tracing: " + bytes);
            }
        }
    }

    /** FSR 3.1 can run with synchronization validation on the Linux test GPU. */
    void framePacing() {
        this.context.waitTicks(60);
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.frameGenerator = FrameGeneratorKind.FSR_3;
            config.frameGeneration = true;
            config.limitGeneratedFrames = true;
        });
        this.context.waitTicks(60);
        FramePresenter.Stats stats =
                this.context.computeOnClient(client -> SunflowerRenderer.instance().framePresenter().stats());
        org.slf4j.LoggerFactory.getLogger("sunflower-gametest").info("Frame pacing {}", stats);
        if (stats.enabled() && (stats.shownPerSecond() <= 0 || !Double.isFinite(stats.offPaceMs()))) {
            throw new AssertionError("Missing frame pacing statistics");
        }
        if (stats.shownPerSecond() > 0) {
            FrameStatus status = this.context.computeOnClient(client -> SunflowerRenderer.instance().currentFrame());
            if (status.generator() != FrameGeneratorKind.FSR_3) {
                throw new AssertionError("Missing active FSR generation in diagnostics");
            }
            this.context.runOnClient(client -> {
                VideoMode mode = client.getWindow().getActiveVideoMode();
                int limit = client.gameRenderer.gameRenderState().framerateLimit;
                if (mode != null && mode.getRefreshRate() >= 2 && limit > mode.getRefreshRate() / 2) {
                    throw new AssertionError("Traced FPS exceeds half the refresh rate");
                }
            });
        }
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        FramePresenter.Stats paused =
                this.context.computeOnClient(client -> SunflowerRenderer.instance().framePresenter().stats());
        if (paused.shownPerSecond() != 0) {
            throw new AssertionError("Frame generation kept stale timings in a debug view");
        }

        // At native size without a warp the generator takes the traced depth and picture motion directly.
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.limitGeneratedFrames = false;
            config.frameWarp = false;
            config.upscaling = UpscalingMode.OFF;
        });
        this.context.waitTicks(30);
        if (stats.enabled() && this.context.computeOnClient(client ->
                SunflowerRenderer.instance().currentFrame().generator()) != FrameGeneratorKind.FSR_3) {
            throw new AssertionError("Native frame generation stopped without a warp");
        }
        this.configure(config -> {
            config.frameWarp = defaults.frameWarp;
            config.upscaling = defaults.upscaling;
            config.frameGeneration = defaults.frameGeneration;
            config.frameGenerator = defaults.frameGenerator;
        });
    }

    /** Every effect with and without it, then bloom in other surroundings. */
    void postProcessing() {
        SunflowerConfig defaults = new SunflowerConfig();
        this.run("gamemode spectator @a");
        this.toggleHud();

        // Lights on a platform close by, and more on pillars in a row that leads away over 110 blocks.
        this.goTo(NIGHT, "0 141 60 -90 8", 400);
        this.run("fill 5 139 50 14 139 70 polished_blackstone");
        this.run("setblock 8 140 54 torch");
        this.run("setblock 8 140 56 lantern");
        this.run("setblock 9 140 58 glowstone");
        this.run("setblock 8 140 60 soul_lantern");
        this.run("setblock 9 140 62 sea_lantern");
        this.run("setblock 8 140 64 redstone_torch");
        this.run("setblock 9 140 66 crying_obsidian");
        this.run("fill 11 139 56 12 139 64 lava");
        for (int distance = 40; distance <= 110; distance += 10) {
            this.run("fill %1$d 139 48 %1$d 139 74 polished_blackstone".formatted(distance));
            this.run("setblock %d 140 50 torch".formatted(distance));
            this.run("setblock %d 140 54 soul_torch".formatted(distance));
            this.run("setblock %d 140 66 lantern".formatted(distance));
            this.run("setblock %d 140 70 redstone_torch".formatted(distance));
        }

        this.goTo(NIGHT, "0 142 60 -90 12", 60);
        this.screenshot("post_lights");
        this.configure(config -> config.bloomStrength = 0.32f);
        this.screenshot("post_lights_strong_bloom");
        this.configure(config -> {
            config.bloomStrength = defaults.bloomStrength;
            config.bloom = false;
        });
        this.screenshot("post_lights_no_bloom");
        this.configure(config -> config.bloom = true);
        this.reloadShaders();
        this.screenshot("post_lights_reloaded");

        int fov = this.context.computeOnClient(client -> client.options.fov().get());
        this.context.runOnClient(client -> client.options.fov().set(30));
        this.goTo(NIGHT, "0 146 60 -90 4", 20);
        this.screenshot("post_distant_lights");
        this.configure(config -> config.distantLightBokeh = false);
        this.screenshot("post_distant_lights_no_bokeh");
        this.configure(config -> {
            config.distantLightBokeh = true;
            config.bloomFog = false;
        });
        this.screenshot("post_distant_lights_no_bloom_fog");
        this.configure(config -> config.bloomFog = true);
        this.context.runOnClient(client -> client.options.fov().set(fov));

        String overForest = "14.823 87 58.499 -72.3 10";
        this.goTo(NOON, overForest, 60);
        this.screenshot("post_grading");
        this.configure(config -> config.saturation = 1);
        this.screenshot("post_grading_saturation_100");
        this.configure(config -> config.saturation = 0);
        this.screenshot("post_grading_saturation_0");
        this.configure(config -> {
            config.saturation = defaults.saturation;
            config.hueKeeping = 1;
        });
        this.screenshot("post_grading_hues_kept");
        this.configure(config -> {
            config.hueKeeping = defaults.hueKeeping;
            config.vignette = false;
        });
        this.screenshot("post_grading_no_vignette");
        this.configure(config -> {
            config.vignette = true;
            config.sharpening = false;
        });
        this.screenshot("post_grading_no_sharpening");
        this.configure(config -> {
            config.sharpening = true;
            config.debugView = DebugView.ALBEDO;
        });

        // Debug views must look the same whatever the settings are.
        this.screenshot("post_debug_albedo");
        this.configure(config -> config.saturation = 0);
        this.screenshot("post_debug_albedo_saturation_0");
        this.configure(config -> {
            config.saturation = defaults.saturation;
            config.debugView = DebugView.NONE;
        });

        // The bloom has another level on a larger screen.
        this.context.takeScreenshot(TestScreenshotOptions.of("post_grading_1440p").withDestinationDir(SCREENSHOTS)
                .withSize(2560, 1440));

        this.goTo(NOON, "14.823 100 58.499 0 -35", 40);
        this.screenshot("post_noon_sun");
        // West of the lights, whose lava falls to the ground.
        this.goTo(SUNSET, "-10 135 58.499 90 0", 40);
        this.screenshot("post_sunset");
        this.configure(config -> config.bloomFog = false);
        this.screenshot("post_sunset_no_bloom_fog");
        this.configure(config -> config.bloomFog = true);

        this.eyeAdaptation();

        this.run("weather rain 1000000");
        this.goTo(NIGHT, "0 142 60 -90 12", 160);
        this.screenshot("post_lights_rain");
        this.run("weather clear 1000000");

        this.goToDimension("the_nether", "-96 94 -96 315 4");
        this.screenshot("post_nether");
        this.configure(config -> config.bloomFog = false);
        this.screenshot("post_nether_no_bloom_fog");
        this.configure(config -> config.bloom = false);
        this.screenshot("post_nether_no_bloom");
        this.configure(config -> {
            config.bloom = true;
            config.bloomFog = true;
        });

        this.run("time set " + NOON);
        this.goToDimension("overworld", overForest);
        this.toggleHud();
    }

    /** A dark room with a window must get brighter, snow in the sun must stay white. */
    private void eyeAdaptation() {
        this.run("fill -46 139 54 -34 146 66 oak_planks hollow");
        this.run("fill -46 141 59 -46 143 61 glass");
        this.run("fill -80 139 40 -60 139 80 snow_block");

        this.goTo(NOON, "-36 140 60.5 90 5", 100);
        this.screenshot("post_dark_room");
        this.configure(config -> config.eyeAdaptation = false);
        this.screenshot("post_dark_room_no_eye_adaptation");
        this.configure(config -> config.eyeAdaptation = true);

        this.goTo(NOON, "-60.5 140 60.5 90 25", 60);
        this.screenshot("post_snow");
        this.configure(config -> config.eyeAdaptation = false);
        this.screenshot("post_snow_no_eye_adaptation");
        this.configure(config -> config.eyeAdaptation = true);
    }
}
