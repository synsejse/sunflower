package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Writes what each translucent quad of a section is made of into its vertices, which blocks around glass are the same
 * glass, and how much air there is in water, so that shaders can tell water from glass, leave out the frames in between
 * and show white water. Block and sky light fill only the lower byte of their 16 bits each; {@code loadSurface} in
 * {@code terrain.slang} reads the upper ones. Used by one mesh worker at a time.
 */
public final class TranslucentMaterials {
    // DefaultVertexFormat.BLOCK, as in terrain.slang.
    private static final int VERTEX_BYTES = SectionGeometry.VERTEX_BYTES;
    private static final int QUAD_VERTICES = 4;
    private static final int QUAD_BYTES = QUAD_VERTICES * VERTEX_BYTES;
    private static final int MATERIAL_OFFSET = 25;
    /** The connections of glass, the air in water. */
    private static final int DETAIL_OFFSET = 27;
    private static final int AXES = 3;
    private static final int UNKNOWN_CONNECTIONS = -1;
    /** The surface of water lies above this, its lower side below it, in blocks. */
    private static final float MIDDLE_OF_BLOCK = 0.5F;

    /** A fluid or model's own quads, before vanilla sorts the indices. */
    private record Run(int firstQuad, int endQuad, TranslucentBlock kind, Block block, long position) {
    }

    private final RenderSectionRegion region;
    private final SectionPos section;
    private final List<Run> runs = new ArrayList<>();
    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
    private final float[] first = new float[AXES];
    private final float[] second = new float[AXES];
    private final float[] normal = new float[AXES];
    private final int[] connections = new int[AXES];
    /** Once there is water. */
    private @Nullable FallingWater fallingWater;

    public TranslucentMaterials(RenderSectionRegion region, SectionPos section) {
        this.region = region;
        this.section = section;
    }

    /** A waterlogged model and its fluid can have the same tint. The emitting call tells them apart. */
    public void addBlock(BlockPos pos, BlockState state, @Nullable FluidState fluid, int firstQuad, int endQuad) {
        TranslucentBlock kind;
        if (fluid != null) {
            kind = TranslucentBlock.of(fluid);
        } else {
            kind = state.is(Blocks.WATER_CAULDRON) ? TranslucentBlock.WATER : TranslucentBlock.of(state);
        }
        if (kind != TranslucentBlock.NONE) {
            this.runs.add(new Run(firstQuad, endQuad, kind, state.getBlock(), pos.asLong()));
        }
    }

    /** The finished vertices supply the winding of water and the face axis of glass. */
    public void mark(MeshData mesh) {
        ByteBuffer vertices = mesh.vertexBuffer();
        for (Run run : this.runs) {
            this.block.set(run.position);
            if (run.kind == TranslucentBlock.WATER) {
                this.markWater(vertices, run);
            } else {
                this.markBlock(vertices, run);
            }
        }
    }

    private void markWater(ByteBuffer vertices, Run run) {
        int blockX = SectionPos.sectionRelative(this.block.getX());
        int blockY = SectionPos.sectionRelative(this.block.getY());
        int blockZ = SectionPos.sectionRelative(this.block.getZ());
        if (this.fallingWater == null) {
            this.fallingWater = new FallingWater(this.region, this.section);
        }
        this.fallingWater.moveTo(blockX, blockY, blockZ);

        for (int i = run.firstQuad; i < run.endQuad; i++) {
            int quad = i * QUAD_BYTES;
            boolean isBack = i > run.firstQuad && this.isBackOf(vertices, quad, quad - QUAD_BYTES);
            int material = (isBack ? TranslucentBlock.WATER_INSIDE : TranslucentBlock.WATER).ordinal();
            if (this.fallingWater.fallsIn() && this.mainAxis(vertices, quad) == 1
                    && vertices.getFloat(quad + Float.BYTES) - blockY > MIDDLE_OF_BLOCK) {
                material |= TranslucentBlock.COVERED_BIT;
            }

            for (int vertex = quad; vertex < quad + QUAD_BYTES; vertex += VERTEX_BYTES) {
                byte air = this.fallingWater.air(
                        vertices.getFloat(vertex) - blockX,
                        vertices.getFloat(vertex + Float.BYTES) - blockY,
                        vertices.getFloat(vertex + 2 * Float.BYTES) - blockZ);
                vertices.put(vertex + MATERIAL_OFFSET, (byte) material);
                vertices.put(vertex + DETAIL_OFFSET, air);
            }
        }
    }

    private void markBlock(ByteBuffer vertices, Run run) {
        Arrays.fill(this.connections, UNKNOWN_CONNECTIONS);
        for (int i = run.firstQuad; i < run.endQuad; i++) {
            int quad = i * QUAD_BYTES;
            int material = run.kind.ordinal();
            int connected = 0;
            if (run.kind.isGlass()) {
                int axis = this.mainAxis(vertices, quad);
                if (this.connections[axis] == UNKNOWN_CONNECTIONS) {
                    this.connections[axis] = this.connections(run.block, axis);
                }
                connected = this.connections[axis];
                if (axis == 1 && this.isSame(run.block, 0, this.normal[1] > 0 ? 1 : -1, 0)) {
                    material |= TranslucentBlock.COVERED_BIT;
                }
            }

            for (int vertex = quad; vertex < quad + QUAD_BYTES; vertex += VERTEX_BYTES) {
                vertices.put(vertex + MATERIAL_OFFSET, (byte) material);
                vertices.put(vertex + DETAIL_OFFSET, (byte) connected);
            }
        }
    }

    /** Whether a quad is the second one of {@code FluidRenderer.addFace}: the same corners the other way round. */
    private boolean isBackOf(ByteBuffer vertices, int quad, int previous) {
        for (int axis = 0; axis < AXES; axis++) {
            int offset = axis * Float.BYTES;
            if (vertices.getFloat(quad + offset) != vertices.getFloat(previous + offset)
                    || vertices.getFloat(quad + VERTEX_BYTES + offset)
                    != vertices.getFloat(previous + 3 * VERTEX_BYTES + offset)) {
                return false;
            }
        }
        return true;
    }

    private int mainAxis(ByteBuffer vertices, int quad) {
        for (int axis = 0; axis < AXES; axis++) {
            int offset = quad + axis * Float.BYTES;
            this.first[axis] = vertices.getFloat(offset + 2 * VERTEX_BYTES) - vertices.getFloat(offset);
            this.second[axis] = vertices.getFloat(offset + 3 * VERTEX_BYTES) - vertices.getFloat(offset + VERTEX_BYTES);
        }
        for (int axis = 0; axis < AXES; axis++) {
            int next = (axis + 1) % AXES;
            int last = (axis + 2) % AXES;
            this.normal[axis] = this.first[next] * this.second[last] - this.first[last] * this.second[next];
        }

        float x = Math.abs(this.normal[0]);
        float y = Math.abs(this.normal[1]);
        float z = Math.abs(this.normal[2]);
        if (y >= x && y >= z) {
            return 1;
        }
        return x >= z ? 0 : 2;
    }

    /**
     * One bit for each of the eight blocks around this one in the plane of the face, row by row. Columns follow the
     * axis after {@code axis}, rows the one after that, as {@code isConnected} in {@code water_glass.slang} expects.
     */
    private int connections(Block glass, int axis) {
        int connections = 0;
        int bit = 1;
        for (int row = -1; row <= 1; row++) {
            for (int column = -1; column <= 1; column++) {
                if (row == 0 && column == 0) {
                    continue;
                }

                boolean same = switch (axis) {
                    case 0 -> this.isSame(glass, 0, column, row);
                    case 1 -> this.isSame(glass, row, 0, column);
                    default -> this.isSame(glass, column, row, 0);
                };
                if (same) {
                    connections |= bit;
                }
                bit <<= 1;
            }
        }
        return connections;
    }

    private boolean isSame(Block glass, int x, int y, int z) {
        this.neighbor.setWithOffset(this.block, x, y, z);
        return this.region.getBlockState(this.neighbor).is(glass);
    }
}
