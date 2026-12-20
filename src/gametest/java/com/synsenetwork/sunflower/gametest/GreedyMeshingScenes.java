package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;

import java.awt.image.BufferedImage;

/**
 * A two-section wall with different textures on the same pair of triangles, before and after a block edit, and a floor
 * of slabs, whose tops are joined between the planes of the block grid.
 */
final class GreedyMeshingScenes extends SceneGroup {
    GreedyMeshingScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void wall() {
        this.run("gamemode spectator @a");
        this.goTo(NOON, "7.5 6.88 -3 0 0", 20);
        this.run("fill -16 0 8 15 7 8 red_concrete");
        this.run("fill -16 8 8 15 15 8 blue_concrete");
        this.configure(config -> config.debugView = DebugView.ALBEDO);

        // Each half has five exposed sides. The seam at x = 0 has no internal faces.
        this.expectTriangles(-16, 10);
        this.expectTriangles(0, 10);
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
        this.expectTriangles(0, 30);
        int hole = this.picture("greedy_hole").getRGB(x, y);
        if ((hole & 255) >= (top & 255) / 2) {
            throw new AssertionError("The opening still shows the blue face");
        }
        this.run("setblock 7 8 8 gold_block");
        this.expectTriangles(0, 10);
        int gold = this.picture("greedy_repaired").getRGB(x, y);
        if ((gold >> 16 & 255) <= (gold & 255) || (gold >> 8 & 255) <= (gold & 255)) {
            throw new AssertionError("Expected the gold block in the opening");
        }

        // A separate half slab shares the layer. Its six faces must still have their original extents.
        this.run("setblock 4 5 5 stone_slab");
        this.expectTriangles(0, 22);
        this.screenshot("greedy_slab");
        this.run("setblock 4 5 5 air");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.run("fill -16 0 8 15 15 8 air");
        this.run("gamemode creative @a");
    }

    void slabFloor() {
        this.run("gamemode spectator @a");
        this.goTo(NOON, "8 9 4 0 90", 20);
        this.run("fill 4 5 2 7 5 5 stone_slab");
        this.run("fill 8 5 2 11 5 5 oak_slab");
        this.configure(config -> config.debugView = DebugView.ALBEDO);

        // One rectangle for all tops half a block up and one for the bottoms, and 24 sides that are no whole faces.
        this.expectTriangles(0, 52);
        // Seen from above with the east on the left: each half of the rectangle has the texture of its own slabs.
        BufferedImage floor = this.picture("greedy_slab_floor");
        int y = floor.getHeight() / 2;
        int oak = floor.getRGB(floor.getWidth() * 3 / 8, y);
        int stone = floor.getRGB(floor.getWidth() * 5 / 8, y);
        if ((oak >> 16 & 255) - (oak & 255) < 40 || Math.abs((stone >> 16 & 255) - (stone & 255)) > 25) {
            throw new AssertionError("Expected oak slabs on the left and stone slabs on the right");
        }

        this.configure(config -> config.debugView = DebugView.NONE);
        this.run("fill 4 5 2 11 5 5 air");
        this.run("gamemode creative @a");
    }

    /** Waits for the worker's replacement and its compaction, which must keep the same triangle count. */
    private void expectTriangles(int x, int expected) {
        BlockPos origin = new BlockPos(x, 0, 0);
        int actual = 0;
        for (int tick = 0; tick < 100; tick++) {
            this.context.waitTick();
            actual = this.context.computeOnClient(client -> {
                SectionBlasManager sections = SunflowerRenderer.instance().sections();
                for (int i = 0; i < sections.instanceCount(); i++) {
                    SectionBlas blas = sections.instance(i);
                    if (blas.origin().equals(origin) && blas.kind() == SectionBlas.Kind.STILL && blas.compacted()) {
                        return blas.triangleCount();
                    }
                }
                return 0;
            });
            if (actual == expected) {
                return;
            }
        }
        throw new AssertionError(origin + " expected " + expected + " compacted triangles, got " + actual);
    }
}
