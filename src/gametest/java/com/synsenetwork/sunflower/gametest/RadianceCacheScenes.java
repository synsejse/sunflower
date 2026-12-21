package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** Still water mirrors a row of lit alcoves. The corners receive light from very short diffuse rays. */
final class RadianceCacheScenes extends SceneGroup {
    /** At this distance half-block cells give about 14 color changes across a row of the cache view. */
    private static final int MIN_EDGES_PER_ROW = 19;
    /** How much brighter the floor should be beside the wall than a short way away. */
    private static final double MIN_BOUNCE_RATIO = 1.45;
    /** A few full buckets can leave holes even in a wall that has been in view for many frames. */
    private static final int MAX_UNKNOWN_PERCENT = 5;

    RadianceCacheScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void courtyard() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NIGHT, "0.5 152 58.5 0 7", 200);
        this.run("fill -16 148 50 16 151 75 polished_deepslate");
        this.run("fill -14 149 53 14 151 67 water");
        this.run("fill -16 152 71 16 159 71 smooth_quartz");
        this.run("fill -16 158 68 16 158 70 deepslate_tiles");
        this.run("fill -16 152 68 16 152 70 smooth_quartz");
        for (int x = -15; x <= 15; x += 5) {
            this.run("fill " + (x - 2) + " 153 68 " + (x - 2) + " 157 70 quartz_pillar");
            this.run("setblock " + x + " 157 70 iron_chain[axis=y]");
            this.run("setblock " + x + " 156 70 lantern[hanging=true]");
        }
        this.configure(config -> {
            config.waterWaves = false;
            config.eyeAdaptation = false;
            config.bloom = false;
            config.volumetricLight = false;
            config.coloredLightFog = false;
        });
        this.context.waitTicks(90);
        this.screenshot("cache_pool");
        this.configure(config -> config.debugView = DebugView.RADIANCE_CACHE);
        this.screenshot("cache_pool_cells");

        this.configure(config -> config.debugView = DebugView.NONE);
        this.goTo(NIGHT, "0.5 153 68.3 -28 21", 80);
        this.screenshot("cache_corner");
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        this.context.waitTicks(35);
        this.screenshot("cache_corner_diffuse");
        this.configure(config -> config.debugView = DebugView.RADIANCE_CACHE);
        this.checkDetail(this.picture("cache_corner_cells"));
        this.sunlitCorner();
        this.crossLevels();
        this.toggleHud();

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.waterWaves = defaults.waterWaves;
            config.softSunShadows = defaults.softSunShadows;
            config.ambientIntensity = defaults.ambientIntensity;
            config.clouds = defaults.clouds;
            config.emissiveLights = defaults.emissiveLights;
            config.eyeAdaptation = defaults.eyeAdaptation;
            config.bloom = defaults.bloom;
            config.volumetricLight = defaults.volumetricLight;
            config.coloredLightFog = defaults.coloredLightFog;
        });
    }

    private void checkDetail(BufferedImage cells) {
        long edges = 0;
        for (int y = 0; y < cells.getHeight(); y++) {
            int previous = cells.getRGB(0, y);
            for (int x = 1; x < cells.getWidth(); x++) {
                int color = cells.getRGB(x, y);
                if (color != previous) {
                    edges++;
                }
                previous = color;
            }
        }
        if (edges < MIN_EDGES_PER_ROW * cells.getHeight()) {
            throw new AssertionError("The nearby corner still uses coarse cells");
        }
    }

    /** The overhang lets the noon sun reach just the bottom eighth of the wall, less than one cell. */
    private void sunlitCorner() {
        this.run("fill -10 150 18 10 150 35 gray_concrete");
        this.run("fill -10 151 20 10 155 20 smooth_quartz");
        this.run("fill -10 153 21 10 153 22 smooth_quartz_slab[type=top]");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.ambientIntensity = 0.25F;
            config.clouds = false;
            config.emissiveLights = false;
            config.softSunShadows = false;
        });
        this.goTo(NOON, "0.5 151 23.5 180 32", 85);
        this.screenshot("cache_sun");
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        this.context.waitTicks(45);
        this.checkBounce(this.picture("cache_sun_diffuse"));
    }

    /** Light from the narrow strip should be strongest where the floor meets the wall. */
    private void checkBounce(BufferedImage diffuse) {
        int width = diffuse.getWidth();
        int height = diffuse.getHeight();
        int near = height * 51 / 100 + 2;
        int offset = height / 24;
        int rows = height / 120;
        long besideWall = 0;
        long fartherAway = 0;
        for (int y = near; y < near + rows; y++) {
            for (int x = width / 4; x < width * 3 / 4; x++) {
                besideWall += ARGB.green(diffuse.getRGB(x, y));
                fartherAway += ARGB.green(diffuse.getRGB(x, y + offset));
            }
        }
        if (besideWall <= MIN_BOUNCE_RATIO * fartherAway) {
            throw new AssertionError("The bounce from the sunlit strip is spread across the floor");
        }
    }

    /** Jump from beyond the overlap straight into it, before the nearer level can collect its own samples. */
    private void crossLevels() {
        this.goTo(NOON, "80.5 165 0.5 0 0", 40);
        this.run("fill 43 139 48 117 191 48 smooth_quartz");
        this.configure(config -> config.debugView = DebugView.RADIANCE_CACHE);
        this.context.waitTicks(85);
        this.screenshot("cache_far");

        // Move between frames. Waiting for a server teleport can give the new cells time to warm up.
        this.context.runOnClient(client -> client.player.snapTo(80.5, 165, 18.5, 0, 0));
        this.checkCoverage(this.picture("cache_arrival"));
        this.context.waitTicks(55);
        this.screenshot("cache_near");
        this.context.runOnClient(client -> client.player.snapTo(80.5, 165, 36.5, 0, 0));
        this.checkCoverage(this.picture("cache_close"));
        this.context.waitTicks(50);
        this.screenshot("cache_settled");
    }

    /** The center of the wall crosses the level boundary. Magenta means neither level has usable light. */
    private void checkCoverage(BufferedImage cells) {
        int unknown = 0;
        int pixels = 0;
        for (int y = cells.getHeight() * 2 / 5; y < cells.getHeight() * 3 / 5; y++) {
            for (int x = cells.getWidth() * 2 / 5; x < cells.getWidth() * 3 / 5; x++) {
                int color = cells.getRGB(x, y);
                if (ARGB.red(color) == 255 && ARGB.green(color) == 0 && ARGB.blue(color) == 255) {
                    unknown++;
                }
                pixels++;
            }
        }
        if (unknown * 100 > pixels * MAX_UNKNOWN_PERCENT) {
            throw new AssertionError("Missing cached light on " + unknown + " of " + pixels + " wall pixels");
        }
    }
}
