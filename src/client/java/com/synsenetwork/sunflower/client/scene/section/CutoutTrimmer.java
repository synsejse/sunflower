package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.data.LightWord;
import com.synsenetwork.sunflower.client.scene.material.SpriteSummary;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.nio.ByteBuffer;

import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.QUAD_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTEX_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTICES_PER_QUAD;

/**
 * Cuts the empty borders off the quads of the cutout layer. A ray has to look up the texture of every quad that it
 * meets, which among plants takes most of its time, and few of them fill theirs. The picture stays the same.
 */
final class CutoutTrimmer {
    private static final int CORNERS = VERTICES_PER_QUAD;

    // Within DefaultVertexFormat.BLOCK.
    private static final int OFFSET_COLOR = 12;
    private static final int OFFSET_U = 16;
    private static final int OFFSET_V = 20;

    /** What a quad has as a whole in the light word, unlike the light and how far wind moves each corner. */
    private static final int FLAGS_MASK = ~(LightWord.VANILLA_MASK
            | LightWord.MAX_WAVE_STRENGTH << LightWord.WAVE_STRENGTH_SHIFT);

    /** In blocks. The two triangles of a more crooked quad each stretch the texture in their own way. */
    private static final float MAX_SKEW = 1e-3F;
    /** Of the width of the texture on the quad. */
    private static final float SAME_UV = 1e-3F;

    private static final int RIGHT = 1;
    private static final int BOTTOM = 2;

    private final SpriteFinder sprites;
    // Of the quad at hand, before it changes.
    private final float[][] positions = new float[3][CORNERS];
    private final float[] u = new float[CORNERS];
    private final float[] v = new float[CORNERS];
    private final int[] colors = new int[CORNERS];
    private final int[] lights = new int[CORNERS];
    private final int[] sides = new int[CORNERS];
    private final float[] shares = new float[CORNERS];

    CutoutTrimmer(SpriteFinder sprites) {
        this.sprites = sprites;
    }

    /**
     * Moves the vertices of a compiled section, after everything that looks at where they are.
     *
     * @param wavingCount how many quads at the end move with the wind
     */
    void finish(MeshData cutout, int wavingCount) {
        ByteBuffer vertices = cutout.vertexBuffer();
        int end = cutout.drawState().vertexCount() * VERTEX_BYTES;
        int firstWaving = end - wavingCount * QUAD_BYTES;
        for (int offset = 0; offset < end; offset += QUAD_BYTES) {
            this.trim(vertices, offset, offset >= firstWaving);
        }
    }

    private void trim(ByteBuffer vertices, int quadOffset, boolean isWaving) {
        float minU = Float.POSITIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        for (int corner = 0; corner < CORNERS; corner++) {
            int offset = quadOffset + corner * VERTEX_BYTES;
            this.u[corner] = vertices.getFloat(offset + OFFSET_U);
            this.v[corner] = vertices.getFloat(offset + OFFSET_V);
            minU = Math.min(minU, this.u[corner]);
            minV = Math.min(minV, this.v[corner]);
            maxU = Math.max(maxU, this.u[corner]);
            maxV = Math.max(maxV, this.v[corner]);
        }
        float width = maxU - minU;
        float height = maxV - minV;
        if (width <= 0 || height <= 0) {
            return;
        }

        TextureAtlasSprite sprite = this.sprites.find((minU + maxU) / 2, (minV + maxV) / 2);
        SpriteSummary bounds = ((SpriteSummary.Holder) sprite.contents()).sunflower$summary();
        // What to cut off each side, as shares of the quad.
        float left = Math.max((sprite.getU(bounds.minX()) - minU) / width, 0);
        float top = Math.max((sprite.getV(bounds.minY()) - minV) / height, 0);
        float right = Math.max((maxU - sprite.getU(bounds.maxX())) / width, 0);
        float bottom = Math.max((maxV - sprite.getV(bounds.maxY())) / height, 0);
        if (isWaving) {
            // The back of a plant shows its texture the other way around. Cut to another width than the front, it would
            // bend a little differently in the wind, and one side would keep all light from the other.
            left = Math.min(left, right);
            right = left;
        }
        if (left + right + top + bottom < SAME_UV) {
            return;
        }
        if (left + right >= 1 || top + bottom >= 1) {
            this.collapse(vertices, quadOffset);
            return;
        }

        int[] sides = this.sides;
        for (int corner = 0; corner < CORNERS; corner++) {
            float x = (this.u[corner] - minU) / width;
            float y = (this.v[corner] - minV) / height;
            if (Math.min(x, 1 - x) > SAME_UV || Math.min(y, 1 - y) > SAME_UV) {
                return;
            }
            sides[corner] = (x > 0.5F ? RIGHT : 0) | (y > 0.5F ? BOTTOM : 0);
        }
        if ((sides[0] ^ sides[2]) != (RIGHT | BOTTOM) || (sides[1] ^ sides[3]) != (RIGHT | BOTTOM)
                || sides[0] == sides[1] || sides[0] == sides[3]) {
            return;
        }

        this.read(vertices, quadOffset);
        if (!this.isParallelogram()) {
            return;
        }

        // Each corner has a neighbour across the width and the other one across the height.
        boolean isWideFirst = (sides[0] ^ sides[1]) == RIGHT;
        for (int corner = 0; corner < CORNERS; corner++) {
            float x = (sides[corner] & RIGHT) != 0 ? right : left;
            float y = (sides[corner] & BOTTOM) != 0 ? bottom : top;
            int across = isWideFirst ? corner ^ 1 : corner ^ 3;
            this.shares[corner] = (1 - x) * (1 - y);
            this.shares[across] = x * (1 - y);
            this.shares[across ^ 2] = (1 - x) * y;
            this.shares[corner ^ 2] = x * y;
            this.write(vertices, quadOffset + corner * VERTEX_BYTES);
        }
    }

    private void read(ByteBuffer vertices, int quadOffset) {
        for (int corner = 0; corner < CORNERS; corner++) {
            int offset = quadOffset + corner * VERTEX_BYTES;
            for (int axis = 0; axis < this.positions.length; axis++) {
                this.positions[axis][corner] = vertices.getFloat(offset + axis * Float.BYTES);
            }
            this.colors[corner] = vertices.getInt(offset + OFFSET_COLOR);
            this.lights[corner] = vertices.getInt(offset + LightWord.OFFSET);
        }
    }

    private boolean isParallelogram() {
        for (float[] axis : this.positions) {
            if (Math.abs(axis[0] - axis[1] + axis[2] - axis[3]) > MAX_SKEW) {
                return false;
            }
        }
        return true;
    }

    /** Puts a corner where it has these shares of all four. */
    private void write(ByteBuffer vertices, int offset) {
        for (int axis = 0; axis < this.positions.length; axis++) {
            vertices.putFloat(offset + axis * Float.BYTES, this.blend(this.positions[axis]));
        }
        vertices.putFloat(offset + OFFSET_U, this.blend(this.u));
        vertices.putFloat(offset + OFFSET_V, this.blend(this.v));

        int color = 0;
        for (int shift = 0; shift < Integer.SIZE; shift += Byte.SIZE) {
            color |= this.blend(this.colors, shift, 0xFF) << shift;
        }
        vertices.putInt(offset + OFFSET_COLOR, color);

        int light = this.blend(this.lights, 0, 0xFF) | this.blend(this.lights, Short.SIZE, 0xFF) << Short.SIZE
                | this.blend(this.lights, LightWord.WAVE_STRENGTH_SHIFT, LightWord.MAX_WAVE_STRENGTH)
                        << LightWord.WAVE_STRENGTH_SHIFT;
        // Roots stand still and don't have them, but what is right above them moves a little.
        for (int corner = 0; corner < CORNERS; corner++) {
            light |= this.shares[corner] > 0 ? this.lights[corner] & FLAGS_MASK : 0;
        }
        vertices.putInt(offset + LightWord.OFFSET, light);
    }

    private float blend(float[] corners) {
        float sum = 0;
        for (int corner = 0; corner < CORNERS; corner++) {
            sum += corners[corner] * this.shares[corner];
        }
        return sum;
    }

    private int blend(int[] corners, int shift, int mask) {
        float sum = 0;
        for (int corner = 0; corner < CORNERS; corner++) {
            sum += (corners[corner] >> shift & mask) * this.shares[corner];
        }
        return Math.round(sum);
    }

    /** Nothing of it shows, but other quads are counted from the start of the layer. */
    private void collapse(ByteBuffer vertices, int quadOffset) {
        for (int corner = 1; corner < CORNERS; corner++) {
            for (int axis = 0; axis < this.positions.length; axis++) {
                vertices.putFloat(quadOffset + corner * VERTEX_BYTES + axis * Float.BYTES,
                        vertices.getFloat(quadOffset + axis * Float.BYTES));
            }
        }
    }
}
