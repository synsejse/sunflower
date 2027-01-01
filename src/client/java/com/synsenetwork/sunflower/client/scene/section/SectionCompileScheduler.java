package com.synsenetwork.sunflower.client.scene.section;

import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Compiles sections vanilla skips outside the camera frustum so behind-camera geometry still casts shadows into view.
 * Also those whose last block has gone: vanilla stops looking at them, and what they showed would stay forever. Walks
 * chunk columns around the camera nearest-first under a per-frame budget.
 */
public final class SectionCompileScheduler {
    private static final int COLUMNS_PER_FRAME = 128;
    private static final int SECTIONS_PER_FRAME = 32;
    /** Up to where blocks outside of the picture are wanted for shadows, light and reflections. */
    private static final int RADIUS_CHUNKS = 16;
    /** Beyond this, scheduling more off-screen sections would delay visible chunks in vanilla's queue. */
    private static final int MAX_QUEUED = 128;

    private List<ChunkPos> offsets = List.of();
    private int radius = -1;
    private int next;
    private SectionPos center;

    /** Runs after vanilla schedules visible sections, which are no longer dirty at this point. */
    public void schedule(ClientLevel level, ViewArea area, SectionUpdateTracker tracker, SectionPos camera, int queued,
                         LevelRenderState output, RenderRegionCache regions) {
        this.setRadius(area.getViewDistance());
        if (!camera.equals(this.center)) {
            this.center = camera;
            this.next = 0;
        }

        int budget = Math.min(SECTIONS_PER_FRAME, MAX_QUEUED - queued);
        int columns = Math.min(COLUMNS_PER_FRAME, this.offsets.size());
        for (int i = 0; i < columns && budget > 0; i++) {
            ChunkPos offset = this.offsets.get(this.next);
            this.next = (this.next + 1) % this.offsets.size();
            boolean isNear = Math.max(Math.abs(offset.x()), Math.abs(offset.z())) <= RADIUS_CHUNKS;
            budget -= this.scheduleColumn(level, area, tracker, camera.x() + offset.x(), camera.z() + offset.z(),
                    isNear, regions, output, budget);
        }
    }

    /** @param withBlocks whether to compile all dirty sections and not only those that have become empty */
    private int scheduleColumn(ClientLevel level, ViewArea area, SectionUpdateTracker tracker, int x, int z,
                               boolean withBlocks, RenderRegionCache regions, LevelRenderState output, int budget) {
        ChunkAccess chunk = level.getChunk(x, z, ChunkStatus.FULL, false);
        if (chunk == null) {
            return 0;
        }

        int scheduled = 0;
        for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
            long node = SectionPos.asLong(x, y, z);
            SectionUpdateTracker.SectionDirtyState state = tracker.getDirtyState(node);
            if (state == null || !state.isDirty()) {
                continue;
            }

            boolean isEmpty = chunk.getSection(level.getSectionIndexFromSectionY(y)).hasOnlyAir();
            if (isEmpty ? !this.hasMesh(area, node) : !withBlocks) {
                continue;
            }

            // The eight neighboring columns only matter once there is something to mesh.
            if (scheduled == 0 && !tracker.hasAllNeighbors(level, node)) {
                break;
            }

            output.sectionUpdateRenderStates.add(
                    new SectionUpdateRenderState(node, state.isDirtyFromPlayer(), regions.createRegion(level, node)));
            state.setNotDirty();
            if (++scheduled == budget) {
                break;
            }
        }

        return scheduled;
    }

    private boolean hasMesh(ViewArea area, long node) {
        SectionRenderDispatcher.RenderSection section = area.getRenderSectionAt(SectionPos.of(node).origin());
        return section != null && section.getSectionMesh() instanceof CompiledSectionMesh;
    }

    private void setRadius(int radius) {
        if (radius == this.radius) {
            return;
        }

        this.radius = radius;
        this.next = 0;
        this.offsets = IntStream.rangeClosed(-radius, radius).boxed()
                .flatMap(x -> IntStream.rangeClosed(-radius, radius).mapToObj(z -> new ChunkPos(x, z)))
                .sorted(Comparator.comparingInt(offset -> offset.x() * offset.x() + offset.z() * offset.z()))
                .toList();
    }
}
