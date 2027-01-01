package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;

import java.awt.image.BufferedImage;

/**
 * A two-section wall with different textures on the same pair of triangles, before and after a block edit, a floor of
 * slabs, whose tops are joined between the planes of the block grid, and stained glass over water, whose faces rays
 * go on through.
 */
final class GreedyMeshingScenes extends SceneGroup {
    /** In pixels, less than half a block at the distance of the glass. */
    private static final int MEAN_RADIUS = 20;

    GreedyMeshingScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void wall() {
        this.run("gamemode spectator @a");
        this.visit("7.5 6.88 -3 0 0");
        this.run("time set " + NOON);
        this.run("fill -16 0 8 15 7 8 red_concrete");
        this.run("fill -16 8 8 15 15 8 blue_concrete");
        this.configure(config -> config.debugView = DebugView.ALBEDO);

        // Each half has five exposed sides. The seam at x = 0 has no internal faces.
        this.expectTriangles(SectionBlas.Kind.STILL, -16, 10);
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 10);
        BufferedImage wall = this.picture("greedy_wall");
        int x = wall.getWidth() / 2;
        int y = wall.getHeight() / 2;
        int top = wall.getRGB(x, y * 2 / 3);
        int bottom = wall.getRGB(x, y * 4 / 3);
        if ((top & 255) <= (top >> 16 & 255) || (bottom >> 16 & 255) <= (bottom & 255)) {
            throw new AssertionError("Expected blue above red on the same rectangle");
        }

        // Four rectangles around the hole on each side, four reveals and three outside edges.
        this.run("setblock 7 8 8 air");
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 30);
        int hole = this.picture("greedy_hole").getRGB(x, y);
        if ((hole & 255) >= (top & 255) / 2) {
            throw new AssertionError("The opening still shows the blue face");
        }
        this.run("setblock 7 8 8 gold_block");
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 10);
        int gold = this.picture("greedy_repaired").getRGB(x, y);
        if ((gold >> 16 & 255) <= (gold & 255) || (gold >> 8 & 255) <= (gold & 255)) {
            throw new AssertionError("Expected the gold block in the opening");
        }

        // A separate half slab shares the layer. Its six faces must still have their original extents.
        this.run("setblock 4 5 5 stone_slab");
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 22);
        this.screenshot("greedy_slab");
        this.run("setblock 4 5 5 air");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.run("fill -16 0 8 15 15 8 air");
        this.run("gamemode creative @a");
    }

    void slabFloor() {
        this.run("gamemode spectator @a");
        this.visit("8 9 4 0 90");
        this.run("time set " + NOON);
        this.run("fill 4 5 2 7 5 5 stone_slab");
        this.run("fill 8 5 2 11 5 5 oak_slab");
        this.configure(config -> config.debugView = DebugView.ALBEDO);

        // Two rectangles for the tops and bottoms, and four rows of half-height sides.
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 12);
        // Seen from above with the east on the left: each half of the rectangle has the texture of its own slabs.
        BufferedImage floor = this.picture("greedy_slab_floor");
        int y = floor.getHeight() / 2;
        int oak = floor.getRGB(floor.getWidth() * 3 / 8, y);
        int stone = floor.getRGB(floor.getWidth() * 5 / 8, y);
        if ((oak >> 16 & 255) - (oak & 255) < 40 || Math.abs((stone >> 16 & 255) - (stone & 255)) > 25) {
            throw new AssertionError("Expected oak slabs on the left and stone slabs on the right");
        }

        // A step along the same plane must split the row where its height changes.
        this.run("fill 8 5 2 11 5 5 oak_planks");
        this.expectTriangles(SectionBlas.Kind.STILL, 0, 20);
        this.configure(config -> config.debugView = DebugView.NONE);
        this.run("fill 4 5 2 11 5 5 air");
        this.run("gamemode creative @a");
    }

    /**
     * Still water in a basin under a roof of stained glass, all in the translucent layer. The surface of the water
     * lies between the planes of the block grid, and each pane tints what is below it in its own color.
     */
    void glassOverWater() {
        this.run("gamemode spectator @a");
        this.visit("8 10 4 0 90");
        this.run("time set " + NOON);
        this.run("fill 3 4 1 12 5 6 stone");
        this.run("fill 4 5 2 11 5 5 water");
        this.run("fill 4 7 2 7 7 5 red_stained_glass");
        this.run("fill 8 7 2 11 7 5 blue_stained_glass");

        // The water has one rectangle seen from above and one from below. The glass has six sides, and both sides
        // of the plane where the two colors meet.
        this.expectTriangles(SectionBlas.Kind.TRANSLUCENT, 0, 20);
        // Over the rim of the basin, whose stone has no color of its own.
        BufferedImage roof = this.picture("greedy_glass_over_water");
        int y = roof.getHeight() * 2 / 7;
        int[] blue = this.meanColor(roof, roof.getWidth() * 3 / 8, y);
        int[] red = this.meanColor(roof, roof.getWidth() * 5 / 8, y);
        if (blue[2] <= blue[0] || red[0] <= red[2]) {
            throw new AssertionError("Expected blue glass on the left and red glass on the right");
        }

        this.run("fill 3 4 1 12 7 6 air");
        this.run("gamemode creative @a");
    }

    /** Red, green and blue over a square around a pixel, as the noise of the light leaves no single one. */
    private int[] meanColor(BufferedImage picture, int centerX, int centerY) {
        int[] sum = new int[3];
        for (int y = centerY - MEAN_RADIUS; y < centerY + MEAN_RADIUS; y++) {
            for (int x = centerX - MEAN_RADIUS; x < centerX + MEAN_RADIUS; x++) {
                int color = picture.getRGB(x, y);
                sum[0] += color >> 16 & 255;
                sum[1] += color >> 8 & 255;
                sum[2] += color & 255;
            }
        }

        int pixels = 4 * MEAN_RADIUS * MEAN_RADIUS;
        return new int[]{sum[0] / pixels, sum[1] / pixels, sum[2] / pixels};
    }

    /** Waits for the worker's replacement and its compaction, which must keep the same triangle count. */
    private void expectTriangles(SectionBlas.Kind kind, int x, int expected) {
        BlockPos origin = new BlockPos(x, 0, 0);
        int actual = 0;
        for (int tick = 0; tick < 100; tick++) {
            this.context.waitTick();
            actual = this.context.computeOnClient(client -> {
                SectionBlasManager sections = SunflowerRenderer.instance().scene.sections;
                for (int i = 0; i < sections.instanceCount(); i++) {
                    SectionBlas blas = sections.instance(i);
                    if (blas.origin().equals(origin) && blas.kind() == kind && blas.compacted()) {
                        return blas.triangleCount();
                    }
                }
                return 0;
            });
            if (actual == expected) {
                return;
            }
        }
        throw new AssertionError(
                origin + " expected " + expected + " compacted " + kind + " triangles, got " + actual);
    }
}
