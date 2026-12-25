package com.synsenetwork.sunflower.client.scene.section;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.nio.ByteBuffer;
import java.util.Set;

import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTICES_PER_QUAD;

/**
 * The quads that a layer's BLAS is built of once greedy meshing has joined faces into rectangles, as the face map
 * that tells a ray which of vanilla's faces it has hit. {@code greedy_mesh.slang} mirrors the words.
 *
 * <p>One word per BLAS quad comes first. Its lowest eight bits are the rectangle's width and height in cells, each
 * minus one in four bits. Both are zero for a face that stands alone, and the 24 bits above them are that face's
 * quad in vanilla's vertices. For a rectangle they are the word at which its cells begin, row by row, behind the
 * words of all quads. A cell is the vertex at the lower corner of its face, counted from the layer's first: the
 * vertex after it is the next along the row, the one before it the next up the column.
 */
public final class GreedyMesh {
    /**
     * The layers whose faces are joined, of which a BLAS has one at most. Not the cutout one: a ray has to look for a
     * hole in each leaf that it crosses, and finding the leaf's block in the face map first slowed down every pass.
     */
    public static final Set<ChunkSectionLayer> LAYERS =
            Set.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.TRANSLUCENT);

    /** The most cells along one side of a rectangle, which is what {@link #SIDE_BITS} can hold. */
    public static final int MAX_SIDE = 16;
    static final int SIDE_BITS = 4;
    /** Where the quad or the first cell begins in the word of a BLAS quad. */
    static final int FIRST_SHIFT = 2 * SIDE_BITS;
    /** How many words a face map can have, as the word of a BLAS quad has 24 bits for a quad or a place in it. */
    static final int MAX_WORDS = 1 << Integer.SIZE - FIRST_SHIFT;

    private static final int SIDE_MASK = MAX_SIDE - 1;
    private static final int SIZE_MASK = (1 << FIRST_SHIFT) - 1;

    private final int[] words;
    /** How many quads the BLAS has, each two triangles. */
    final int quadCount;
    final QuadIndexBuffer.Format format;

    /**
     * @param quads the words of the BLAS quads, whose rectangles count their cells from the start of {@code cells}
     * @param cells the cells of all rectangles
     */
    GreedyMesh(int[] quads, int quadCount, int[] cells, int cellCount, int faceCount) {
        this.format = QuadIndexBuffer.Format.forQuads(faceCount);
        this.quadCount = quadCount;
        this.words = new int[quadCount + cellCount];
        for (int i = 0; i < quadCount; i++) {
            boolean alone = (quads[i] & SIZE_MASK) == 0;
            this.words[i] = alone ? quads[i] : quads[i] + (quadCount << FIRST_SHIFT);
        }
        System.arraycopy(cells, 0, this.words, quadCount, cellCount);
    }

    /** Of the face map. */
    public int sizeBytes() {
        return this.words.length * Integer.BYTES;
    }

    /** Writes the face map, which stays on the GPU for as long as the BLAS does. */
    public void write(ByteBuffer out) {
        out.asIntBuffer().put(this.words);
    }

    /** Of the indices that the build reads, which nothing needs after it. */
    public int indexBytes() {
        return this.quadCount * this.format.quadBytes;
    }

    /**
     * Writes the indices of the four outside corners of every BLAS quad among vanilla's vertices, in the order of
     * {@code QuadIndexBuffer}. {@code GreedyQuad.corners} in {@code greedy_mesh.slang} finds the same ones.
     */
    public void writeIndices(ByteBuffer out) {
        this.writeIndices(out, 0, this.quadCount);
    }

    /** The worker's pages start and end on whole quads of six indices, for either index width. */
    public void writeIndices(ByteBuffer[] pages) {
        int first = 0;
        for (ByteBuffer page : pages) {
            int end = first + page.limit() / this.format.quadBytes;
            this.writeIndices(page, first, end);
            first = end;
        }
    }

    private void writeIndices(ByteBuffer out, int start, int end) {
        for (int i = start; i < end; i++) {
            int word = this.words[i];
            int first = word >>> FIRST_SHIFT;
            if ((word & SIZE_MASK) == 0) {
                int a = first * VERTICES_PER_QUAD;
                this.format.write(out, a, a + 1, a + 2, a + 3);
                continue;
            }

            int width = (word & SIDE_MASK) + 1;
            int height = (word >> SIDE_BITS & SIDE_MASK) + 1;
            int a = this.words[first];
            int b = this.corner(this.words[first + width - 1], 1);
            int c = this.corner(this.words[first + width * height - 1], 2);
            int d = this.corner(this.words[first + width * (height - 1)], 3);
            this.format.write(out, a, b, c, d);
        }
    }

    /** The vertex of a cell's face that is so many corners around from its lower one. */
    private int corner(int cell, int steps) {
        int quadMask = -VERTICES_PER_QUAD;
        return (cell & quadMask) | ((cell + steps) & ~quadMask);
    }
}
