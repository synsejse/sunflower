package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.acceleration.BlasBatch;

import java.nio.ByteBuffer;

/**
 * The triangles of vanilla's quads in the order 0, 1, 2, 2, 3, 0, which {@code terrain.slang} mirrors. Which of the two
 * widths it is depends on the number of source quads: joining faces can still leave the last vertex in use.
 */
public enum QuadIndices {
    SHORT(BlasBatch.Indices.SHORT, Short.BYTES),
    INT(BlasBatch.Indices.INT, Integer.BYTES);

    public static final int VERTICES_PER_QUAD = 4;
    /** How many quads {@link #SHORT} reaches. */
    public static final int SHORT_QUADS = (1 << Short.SIZE) / VERTICES_PER_QUAD;
    private static final int INDICES_PER_QUAD = 6;

    /** What a BLAS build calls it. */
    public final BlasBatch.Indices type;
    public final int quadBytes;

    QuadIndices(BlasBatch.Indices type, int indexBytes) {
        this.type = type;
        this.quadBytes = INDICES_PER_QUAD * indexBytes;
    }

    public static QuadIndices forQuads(int count) {
        return count <= SHORT_QUADS ? SHORT : INT;
    }

    /** Writes the two triangles of the quad with these corners. */
    public void write(ByteBuffer out, int a, int b, int c, int d) {
        if (this == SHORT) {
            out.putShort((short) a).putShort((short) b).putShort((short) c);
            out.putShort((short) c).putShort((short) d).putShort((short) a);
        } else {
            out.putInt(a).putInt(b).putInt(c);
            out.putInt(c).putInt(d).putInt(a);
        }
    }
}
