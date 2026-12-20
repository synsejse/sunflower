package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.awt.image.BufferedImage;

/** Checks that the wireframe follows the BLAS triangles across material boundaries and section rebuilds. */
final class WireframeScenes extends SceneGroup {
    WireframeScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void triangles() {
        this.run("gamemode spectator @a");
        this.goTo(NOON, "8 6.38 -7 0 0", 20);
        this.run("fill 0 0 8 7 15 8 red_concrete");
        this.run("fill 8 0 8 15 15 8 oak_planks");
        this.configure(config -> config.debugView = DebugView.WIREFRAME);
        this.context.waitTicks(20);

        // A row across the wall crosses only the two outside edges and the diagonal, even across two materials.
        BufferedImage wall = this.picture("wireframe_wall");
        int edges = this.joinedEdges(wall, wall.getHeight() * 2 / 5, 0, wall.getWidth());
        if (edges != 3) {
            throw new AssertionError("Expected three cyan edges across the joined wall, got " + edges);
        }

        // Splitting the rectangle introduces new edges. The slab keeps its own white triangles in the same BLAS.
        this.run("fill 6 6 8 9 9 8 air");
        this.run("setblock 12 6 5 stone_slab");
        this.context.waitTicks(20);
        this.screenshot("wireframe_opening");
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        this.screenshot("wireframe_albedo");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("wireframe_finished");
        this.run("fill 0 0 5 15 15 8 air");
        this.run("gamemode creative @a");
    }
}
