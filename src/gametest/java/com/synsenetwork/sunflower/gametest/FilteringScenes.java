package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** Textures in the distance and the outline around the targeted block. */
final class FilteringScenes extends SceneGroup {
    FilteringScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Long floors and walls at a grazing angle with each level of filtering, then each style of the block outline. */
    void filtering() {
        this.run("gamemode creative @a");
        this.run("tp @a 300.5 -60 0.5");
        this.context.waitTicks(40);
        this.run("fill 286 -61 2 290 -61 64 bricks");
        this.run("fill 291 -61 2 295 -61 64 oak_planks");
        this.run("fill 296 -61 2 300 -61 64 chiseled_stone_bricks");
        this.run("fill 301 -61 2 305 -61 64 magenta_glazed_terracotta");
        this.run("fill 306 -61 2 310 -61 64 iron_block");
        this.run("fill 285 -60 2 285 -55 64 stone_bricks");
        this.run("fill 311 -60 2 311 -58 64 oak_leaves[persistent=true]");
        // Cutouts seen along their planes, and water that flows, whose texture is turned.
        this.run("fill 303 -60 12 303 -60 40 iron_bars");
        this.run("fill 298 -60 12 298 -60 40 rail");
        this.run("setblock 288 -59 20 water");
        this.toggleHud();

        String alongFloor = "300.5 -60 0.5 0 5";
        this.goTo(NOON, alongFloor, 80);
        for (int level : new int[]{1, 2, 4, 8, 16}) {
            this.configure(config -> config.anisotropicFilter = level);
            this.screenshot("filtering_" + level + "x");
            this.configure(config -> config.debugView = DebugView.ALBEDO);
            this.screenshot("filtering_" + level + "x_albedo");
            this.configure(config -> config.debugView = DebugView.NONE);
        }
        this.configure(config -> config.anisotropicFilter = new SunflowerConfig().anisotropicFilter);
        this.goTo(NOON, "288.5 -60 0.5 8 0", 20);
        this.screenshot("filtering_wall");
        this.goTo(NOON, "300.5 -60 4.5 0 60", 20);
        this.screenshot("filtering_closeup");

        // An atlas with a single level.
        int mipLevels = this.context.computeOnClient(client -> client.options.mipmapLevels().get());
        this.setMipLevels(0);
        this.goTo(NOON, alongFloor, 100);
        this.screenshot("filtering_no_mip_levels");
        this.setMipLevels(mipLevels);
        this.toggleHud();

        this.outlineStyles();
    }

    private void setMipLevels(int levels) {
        CompletableFuture<Void> reload = this.context.computeOnClient(client -> {
            client.options.mipmapLevels().set(levels);
            client.updateMaxMipLevel(levels);
            return client.delayTextureReload();
        });
        this.context.waitFor(client -> reload.isDone(), 1200);
    }

    private void outlineStyles() {
        this.run("tp @a 330.5 -60 0.5");
        this.context.waitTicks(20);
        this.run("setblock 330 -60 3 quartz_block");
        this.run("setblock 334 -60 3 black_concrete");
        this.run("setblock 338 -60 3 oak_stairs[facing=south]");
        String[] blocks = {"bright", "dark", "stairs"};

        for (SelectionOutlineStyle style : SelectionOutlineStyle.values()) {
            this.configure(config -> config.selectionOutline = style);
            for (int i = 0; i < blocks.length; i++) {
                this.goTo(NOON, (330.9 + i * 4) + " -60 0.9 5 28", 10);
                this.screenshot("outline_" + style.name().toLowerCase(Locale.ROOT) + "_" + blocks[i]);
            }
        }

        // From on top of the block, where some of the edges are behind the camera.
        this.goTo(NOON, "330.5 -59 3.5 0 70", 10);
        this.screenshot("outline_versatile_below");
        this.reloadShaders();
        this.screenshot("outline_versatile_reloaded");
        this.configure(config -> config.selectionOutline = new SunflowerConfig().selectionOutline);
    }
}
