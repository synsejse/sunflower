package com.synsenetwork.sunflower.client.scene.dynamic;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the chests, banners and other block entities around the camera that are out of its view. Vanilla only looks for
 * them in the sections that it sees, but the others still cast shadows and show in mirrors. Render thread only.
 */
public final class BlockEntityExtraction {
    private static final int RADIUS_CHUNKS =
            SectionPos.blockToSectionCoord(EntityExtraction.OUT_OF_VIEW_DISTANCE);

    /** Positions of what vanilla has found. */
    private final LongOpenHashSet inView = new LongOpenHashSet();
    private final List<BlockEntity> outOfView = new ArrayList<>();

    /** @param states what vanilla has found, to which this adds the rest */
    public void addOutOfView(ClientLevel level, BlockEntityRenderDispatcher dispatcher, Vec3 camera, float partialTick,
                             List<BlockEntityRenderState> states) {
        this.inView.clear();
        for (BlockEntityRenderState state : states) {
            this.inView.add(state.blockPos.asLong());
        }

        int centerX = SectionPos.posToSectionCoord(camera.x);
        int centerZ = SectionPos.posToSectionCoord(camera.z);
        for (int x = centerX - RADIUS_CHUNKS; x <= centerX + RADIUS_CHUNKS; x++) {
            for (int z = centerZ - RADIUS_CHUNKS; z <= centerZ + RADIUS_CHUNKS; z++) {
                if (!(level.getChunk(x, z, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) {
                    continue;
                }

                for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                    BlockPos position = blockEntity.getBlockPos();
                    if (position.closerToCenterThan(camera, EntityExtraction.OUT_OF_VIEW_DISTANCE)
                            && !this.inView.contains(position.asLong())) {
                        this.outOfView.add(blockEntity);
                    }
                }
            }
        }

        // A renderer that looks up neighbors, like that of chests, can add block entities to the chunks.
        for (BlockEntity blockEntity : this.outOfView) {
            BlockEntityRenderState state = dispatcher.tryExtractRenderState(blockEntity, partialTick, null, false);
            if (state != null) {
                ((OutOfViewTag) state).sunflower$setOutOfView(true);
                states.add(state);
            }
        }
        this.outOfView.clear();
    }
}
