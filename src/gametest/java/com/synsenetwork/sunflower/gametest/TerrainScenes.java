package com.synsenetwork.sunflower.gametest;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/** Checks the actual buffers behind the forest, including meshes outside the camera frustum, and what goes there. */
final class TerrainScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final long MIB = 1L << 20;

    TerrainScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void forest() {
        this.run("gamemode spectator @a");
        this.goTo(MORNING, "14.823 87 58.499 -72.3 23");
        this.settle();
        this.context.runOnClient(client -> this.checkHeaps(client.levelRenderer));
        this.screenshot("terrain_forest");
        this.run("gamemode creative @a");
    }

    /** The only block of a section goes while the player looks elsewhere. It must not stay there as a ghost. */
    void lastBlockOutOfView() {
        BlockPos block = new BlockPos(14, 201, 70);
        String place = "setblock " + block.getX() + " " + block.getY() + " " + block.getZ() + " ";
        this.run("gamemode spectator @a");
        this.visit("14.5 200 58.5 0 0");
        this.run(place + "sea_lantern");
        this.settle();
        if (!this.hasMesh(block)) {
            throw new AssertionError("A single block in the air has no mesh");
        }

        this.goTo(MORNING, "14.5 200 58.5 180 0");
        this.settle();
        this.run(place + "air");
        this.goTo(MORNING, "14.5 200 40.5 180 0");
        this.settle();
        this.goTo(MORNING, "14.5 200 40.5 0 0");
        this.screenshot("terrain_empty_section");
        if (this.hasMesh(block)) {
            throw new AssertionError("A block that was broken out of view is still there");
        }
        this.run("gamemode creative @a");
    }

    private boolean hasMesh(BlockPos block) {
        return this.context.computeOnClient(client -> client.levelRenderer.viewArea().getRenderSectionAt(block)
                .getSectionMesh() instanceof CompiledSectionMesh);
    }

    private void checkHeaps(LevelRenderer renderer) {
        ViewArea area = renderer.viewArea();
        SectionPos center = area.getCameraSectionPos();
        int radius = area.getViewDistance();
        Set<GpuBuffer> vertices = new HashSet<>();
        Set<GpuBuffer> indices = new HashSet<>();
        SectionRenderDispatcher dispatcher = renderer.sectionRenderDispatcher();
        dispatcher.lock();
        try {
            for (int x = center.x() - radius; x <= center.x() + radius; x++) {
                for (int z = center.z() - radius; z <= center.z() + radius; z++) {
                    for (int y = area.minSectionY(); y <= area.maxSectionY(); y++) {
                        BlockPos origin = SectionPos.of(x, y, z).origin();
                        SectionRenderDispatcher.RenderSection section = area.getRenderSectionAt(origin);
                        if (section == null || !(section.getSectionMesh() instanceof CompiledSectionMesh mesh)) {
                            continue;
                        }

                        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                            if (mesh.getSectionDraw(layer) == null) {
                                continue;
                            }

                            SectionRenderDispatcher.RenderSectionBufferSlice slice =
                                    dispatcher.getRenderSectionSlice(mesh, layer);
                            if (slice == null) {
                                throw new AssertionError("Missing terrain slice at " + origin);
                            }
                            vertices.add(slice.vertexBuffer());
                            if (slice.indexBuffer() != null) {
                                indices.add(slice.indexBuffer());
                            }
                        }
                    }
                }
            }

            long vertexBytes = vertices.stream().mapToLong(GpuBuffer::size).sum();
            long indexBytes = indices.stream().mapToLong(GpuBuffer::size).sum();
            LOGGER.info("Terrain heaps in use at 12 chunks, vertices {} MiB, indices {} MiB",
                    vertexBytes / MIB, indexBytes / MIB);
            if (vertices.stream().noneMatch(buffer -> buffer.size() == SectionGeometry.VERTEX_HEAP_BYTES)
                    || indices.stream().noneMatch(buffer -> buffer.size() == SectionGeometry.INDEX_HEAP_BYTES)
                    || SunflowerRenderer.instance().stats().blas().blasCount() == 0) {
                throw new AssertionError("Expected traced terrain and sorted water in the forest");
            }
        } finally {
            dispatcher.unlock();
        }
    }
}
