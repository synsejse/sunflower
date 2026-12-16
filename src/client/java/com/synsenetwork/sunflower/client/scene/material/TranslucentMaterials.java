package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.ByteBuffer;

/**
 * Writes what each translucent quad of a section is made of into its vertices, and which blocks around glass are the
 * same glass, so that shaders can tell water from glass and leave out the frames in between. Block and sky light fill
 * only the lower byte of their 16 bits each; {@code loadSurface} in {@code terrain.slang} reads the upper ones.
 * Used by one mesh worker at a time.
 */
public final class TranslucentMaterials {
    // TranslucentBlock in vertex_light_word.slang.
    private static final int NONE = 0;
    private static final int WATER = 1;
    /** A water surface seen from within the water. */
    private static final int WATER_INSIDE = 2;
    private static final int GLASS = 3;
    private static final int STAINED_GLASS = 4;
    private static final int TINTED_GLASS = 5;
    private static final int ICE = 6;
    private static final int SLIME = 7;
    private static final int HONEY = 8;
    /** Above the material: the upper or lower end of a pane that the next one covers. */
    private static final int COVERED_BIT = 1 << 4;

    // DefaultVertexFormat.BLOCK, as in terrain.slang.
    private static final int VERTEX_BYTES = SectionGeometry.VERTEX_BYTES;
    private static final int QUAD_VERTICES = 4;
    private static final int QUAD_BYTES = QUAD_VERTICES * VERTEX_BYTES;
    private static final int COLOR_OFFSET = 12;
    private static final int MATERIAL_OFFSET = 25;
    private static final int CONNECTIONS_OFFSET = 27;
    private static final int RGB_MASK = 0xFFFFFF;

    /** Less than the 0.001 that fluids keep from the sides of their block, so it works for both of their sides. */
    private static final float INWARD_OFFSET = 5e-4f;

    private final RenderSectionRegion region;
    private final BlockPos origin;
    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
    private final float[] normal = new float[3];

    public TranslucentMaterials(RenderSectionRegion region, SectionPos section) {
        this.region = region;
        this.origin = section.origin();
    }

    /** Marks all quads of the translucent layer. They must not have been uploaded yet. */
    public void mark(MeshData mesh) {
        ByteBuffer vertices = mesh.vertexBuffer();
        int quadCount = mesh.drawState().vertexCount() / QUAD_VERTICES;

        for (int i = 0; i < quadCount; i++) {
            int quad = i * QUAD_BYTES;
            if (!this.locate(vertices, quad)) {
                continue;
            }

            BlockState state = this.region.getBlockState(this.block);
            int material = this.materialOf(state);
            // A waterlogged block has quads of its own, which no biome tints.
            boolean isTinted = (vertices.getInt(quad + COLOR_OFFSET) & RGB_MASK) != RGB_MASK;
            boolean isFluid = state.getFluidState().is(FluidTags.WATER) && (material == NONE || isTinted);
            if (isFluid || state.is(Blocks.WATER_CAULDRON)) {
                material = i > 0 && this.isBackOf(vertices, quad, quad - QUAD_BYTES) ? WATER_INSIDE : WATER;
            }
            if (material == NONE) {
                continue;
            }

            int connections = 0;
            if (material == GLASS || material == STAINED_GLASS || material == TINTED_GLASS) {
                int axis = this.mainAxis();
                connections = this.connections(state.getBlock(), axis);
                if (axis == 1 && this.isSame(state.getBlock(), 0, this.normal[1] > 0 ? 1 : -1, 0)) {
                    material |= COVERED_BIT;
                }
            }

            for (int vertex = quad; vertex < quad + QUAD_BYTES; vertex += VERTEX_BYTES) {
                vertices.put(vertex + MATERIAL_OFFSET, (byte) material);
                vertices.put(vertex + CONNECTIONS_OFFSET, (byte) connections);
            }
        }
    }

    /** Finds the block and the normal of a quad. False if the quad has no area. */
    private boolean locate(ByteBuffer vertices, int quad) {
        float[] middle = new float[3];
        float[] first = new float[3];
        float[] second = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            int offset = quad + axis * Float.BYTES;
            float a = vertices.getFloat(offset);
            float b = vertices.getFloat(offset + VERTEX_BYTES);
            float c = vertices.getFloat(offset + 2 * VERTEX_BYTES);
            float d = vertices.getFloat(offset + 3 * VERTEX_BYTES);
            middle[axis] = (a + b + c + d) / QUAD_VERTICES;
            first[axis] = c - a;
            second[axis] = d - b;
        }

        float lengthSquared = 0;
        for (int axis = 0; axis < 3; axis++) {
            int next = (axis + 1) % 3;
            int last = (axis + 2) % 3;
            this.normal[axis] = first[next] * second[last] - first[last] * second[next];
            lengthSquared += this.normal[axis] * this.normal[axis];
        }
        if (lengthSquared <= 0) {
            return false;
        }

        float inward = INWARD_OFFSET / (float) Math.sqrt(lengthSquared);
        this.block.set(this.origin.getX() + Math.floor(middle[0] - this.normal[0] * inward),
                this.origin.getY() + Math.floor(middle[1] - this.normal[1] * inward),
                this.origin.getZ() + Math.floor(middle[2] - this.normal[2] * inward));
        return true;
    }

    private int materialOf(BlockState state) {
        if (state.is(Blocks.GLASS) || state.is(Blocks.GLASS_PANE)) {
            return GLASS;
        }
        if (state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE)) {
            return ICE;
        }

        return switch (state.getBlock()) {
            case StainedGlassBlock _, StainedGlassPaneBlock _ -> STAINED_GLASS;
            case TintedGlassBlock _ -> TINTED_GLASS;
            case SlimeBlock _ -> SLIME;
            case HoneyBlock _ -> HONEY;
            default -> NONE;
        };
    }

    /** Whether a quad is the second one of {@code FluidRenderer.addFace}: the same corners the other way round. */
    private boolean isBackOf(ByteBuffer vertices, int quad, int previous) {
        for (int axis = 0; axis < 3; axis++) {
            int offset = axis * Float.BYTES;
            if (vertices.getFloat(quad + offset) != vertices.getFloat(previous + offset)
                    || vertices.getFloat(quad + VERTEX_BYTES + offset)
                    != vertices.getFloat(previous + 3 * VERTEX_BYTES + offset)) {
                return false;
            }
        }
        return true;
    }

    private int mainAxis() {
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
        int[] offset = new int[3];
        int connections = 0;
        int bit = 1;
        for (int row = -1; row <= 1; row++) {
            for (int column = -1; column <= 1; column++) {
                if (row == 0 && column == 0) {
                    continue;
                }

                offset[(axis + 1) % 3] = column;
                offset[(axis + 2) % 3] = row;
                if (this.isSame(glass, offset[0], offset[1], offset[2])) {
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
