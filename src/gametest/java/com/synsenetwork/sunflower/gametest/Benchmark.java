package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.warp.CameraTurn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/** Measures instead of taking screenshots. */
final class Benchmark extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    Benchmark(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Looks over the forest with everything on, then without each part. The log has the times, see GpuProfiler. */
    void benchmark() {
        this.run("gamemode spectator @a");
        this.context.runOnClient(client -> {
            client.options.framerateLimit().set(260);
            client.options.enableVsync().set(false);
            client.gui.hud.toggle();
        });
        this.goTo(MORNING, "14.823 87 58.499 -72.3 23", 400);

        this.measure("everything", config -> {
        });
        this.measure("no radiance cache", config -> config.radianceCache = false);
        this.configure(config -> config.radianceCache = true);
        this.measure("no ReSTIR GI", config -> config.restirGi = false);
        this.configure(config -> config.restirGi = true);
        this.measure("no denoiser", config -> {
            config.denoiseDiffuse = false;
            config.denoiseSpecular = false;
        });
        this.configure(config -> {
            config.denoiseDiffuse = true;
            config.denoiseSpecular = true;
        });
        this.measure("sharp sun shadows", config -> config.softSunShadows = false);
        this.configure(config -> config.softSunShadows = true);
        this.measure("no averaged volumetrics", config -> config.denoiseVolumetrics = false);
        this.configure(config -> config.denoiseVolumetrics = true);
        this.measure("no anti-aliasing", config -> {
            config.taa = false;
            config.fxaa = false;
        });
        this.configure(config -> {
            config.taa = true;
            config.fxaa = true;
        });
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp()
                .setTestTurn(CameraTurn.NONE, new CameraTurn(8, -4)));
        this.measure("turned by the frame warp", config -> {
        });
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().clearTestTurn());
        this.measure("no margin around the frame warp", config -> config.frameWarpOverscan = 0);
        this.configure(config -> config.frameWarpOverscan = new SunflowerConfig().frameWarpOverscan);
        this.measure("no frame warp", config -> config.frameWarp = false);
        this.configure(config -> config.frameWarp = true);
        this.measure("no clouds", config -> config.clouds = false);
        this.measure("no volumetrics", config -> {
            config.volumetricLight = false;
            config.coloredLightFog = false;
        });
        this.measure("no reflections", config -> config.specularReflections = false);
        this.measure("no diffuse GI", config -> config.diffuseGi = false);
        this.measure("sun only", config -> config.emissiveLights = false);
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.clouds = defaults.clouds;
            config.volumetricLight = defaults.volumetricLight;
            config.coloredLightFog = defaults.coloredLightFog;
            config.specularReflections = defaults.specularReflections;
            config.diffuseGi = defaults.diffuseGi;
            config.emissiveLights = defaults.emissiveLights;
        });
        this.goTo(NIGHT, "14.823 87 58.499 -72.3 23", 40);
        this.measure("everything at night", config -> {
        });
        this.measure("no radiance cache at night", config -> config.radianceCache = false);
        this.configure(config -> config.radianceCache = true);
        this.measure("no ReSTIR GI at night", config -> config.restirGi = false);
        this.configure(config -> config.restirGi = true);
        this.goTo(MORNING, "14.823 87 58.499 -72.3 -12", 40);
        this.measure("looking up at the clouds", config -> {
        });
        this.measure("looking up without clouds", config -> config.clouds = false);
        this.configure(config -> config.clouds = true);
        this.goTo(MORNING, "14.823 192 58.499 -62 0", 40);
        this.measure("among the clouds", config -> {
        });
    }

    private void measure(String name, Consumer<SunflowerConfig> change) {
        // The game clears keyboard activity on its own after a while, and then draws fewer frames.
        this.context.getInput().pressKey(InputConstants.KEY_LSHIFT);
        this.configure(change);
        LOGGER.info("Benchmark: {}. The first report still has frames from before in it.", name);
        this.context.waitTicks(160);
        LOGGER.info("Benchmark: {} at {} fps", name, this.context.computeOnClient(Minecraft::getFps));
    }
}
