package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** Turns whatever primitives vanilla emits into {@code DynamicVertex} triangles with the winding vanilla draws. */
final class DynamicVertexConsumer implements VertexConsumer {
    // Word offsets into a DynamicVertex, mirrored in terrain.slang.
    private static final int POSITION = 0;
    private static final int COLOR = 3;
    private static final int UV = 4;
    private static final int LIGHT = 6;
    private static final int NORMAL = 7;

    private static final int MAX_PRIMITIVE_VERTICES = 4;
    private static final float SNORM8_MAX = 127;
    // The light word of vertex_light_word.slang. Particles bring its last byte along, see SingleQuadParticleMixin.
    private static final int LIGHT_LEVELS = 0xFFFF00FF;
    private static final int EFFECTS_SHIFT = 8;
    private static final int EFFECT_HURT = 1 << 4;
    private static final int EFFECT_GLINT_SHIFT = 5;
    private static final int GLINT_MASK = 3;
    private static final int MAX_WHITE = 15;
    /** The rows of vanilla's overlay texture below this one are red, all others go from clear to white. */
    private static final int FIRST_WHITE_ROW = 8;
    /**
     * The front of a held item and its sides only meet up to rounding, and so close to the camera many rays would slip
     * through. So all of them lie this much deeper, in blocks.
     */
    private static final float HAND_DEPTH = 1 / 16384F;
    /**
     * How far they reach beyond their edges. Less would open inner corners. More would stretch the texture of the front
     * so far that it no longer covers the sides.
     */
    private static final float HAND_OVERLAP = 1.25F * HAND_DEPTH;

    private final int[] primitive = new int[MAX_PRIMITIVE_VERTICES * DynamicMesh.VERTEX_INTS];

    private DynamicMesh mesh;
    private DynamicMaterial material;
    private float normalOffset;
    private @Nullable HandPlacement hand;
    private final Vector3f position = new Vector3f();
    private final Vector3f normal = new Vector3f();
    private int pendingVertices;
    /** How many of these the last primitive had too. */
    private int keptVertices;
    private int emittedStripTriangles;

    private boolean hasVertex;
    private int color;
    private float u;
    private float v;
    private int light;
    private int overlay;

    /** @param normalOffset how far to lift vertices off surfaces that earlier layers drew in the same place */
    void begin(DynamicMesh mesh, DynamicMaterial material, float normalOffset, @Nullable HandPlacement hand) {
        this.end();
        this.mesh = mesh;
        this.material = material;
        this.normalOffset = normalOffset;
        this.hand = hand;
    }

    /** Emits what is complete; a primitive that lacks vertices is dropped, as it would be in a draw. */
    void end() {
        this.completeVertex();
        this.pendingVertices = 0;
        this.keptVertices = 0;
        this.emittedStripTriangles = 0;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        this.completeVertex();
        this.hasVertex = true;
        this.position.set(x, y, z);
        this.color = this.material.defaultColor();
        this.u = 0;
        this.v = 0;
        this.light = LightCoordsUtil.FULL_BRIGHT;
        this.normal.zero();
        this.overlay = 0;
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        return this.setColor(ARGB.color(a, r, g, b));
    }

    @Override
    public VertexConsumer setColor(int color) {
        this.color = color;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        this.u = u + this.material.uOffset();
        this.v = v + this.material.vOffset();
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        if (!this.material.ignoresOverlay()) {
            this.overlay = v < FIRST_WHITE_ROW ? EFFECT_HURT : Math.clamp(u, 0, MAX_WHITE);
        }
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        this.light = u & 0xFFFF | v << 16;
        return this;
    }

    @Override
    public VertexConsumer setUv3(float u, float v) {
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        // What displays have flattened to no thickness has none.
        if (Float.isFinite(x + y + z)) {
            this.normal.set(x, y, z);
        }
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this;
    }

    private void completeVertex() {
        if (!this.hasVertex) {
            return;
        }

        this.hasVertex = false;
        int offset = this.pendingVertices * DynamicMesh.VERTEX_INTS;
        if (this.hand != null) {
            this.hand.position.transformPosition(this.position);
            this.hand.rotation.transformDirection(this.normal);
        }
        this.position.fma(this.hand == null ? this.normalOffset : this.normalOffset - HAND_DEPTH, this.normal);
        this.primitive[offset + POSITION] = Float.floatToRawIntBits(this.position.x);
        this.primitive[offset + POSITION + 1] = Float.floatToRawIntBits(this.position.y);
        this.primitive[offset + POSITION + 2] = Float.floatToRawIntBits(this.position.z);
        this.primitive[offset + COLOR] = ARGB.toABGR(this.color);
        this.primitive[offset + UV] = Float.floatToRawIntBits(this.u);
        this.primitive[offset + UV + 1] = Float.floatToRawIntBits(this.v);
        int effects = this.overlay | this.material.glint() << EFFECT_GLINT_SHIFT;
        this.primitive[offset + LIGHT] = this.light & LIGHT_LEVELS | effects << EFFECTS_SHIFT;
        this.primitive[offset + NORMAL] = this.packedNormal();
        this.pendingVertices++;

        if (this.pendingVertices == this.material.topology().primitiveLength) {
            this.emitPrimitive();
        }
    }

    /** Gives vertices that were already written the enchantment glint, in place of any they have. */
    void addGlint(DynamicMesh target, int firstVertex, int endVertex, int glint) {
        int glintBits = glint << EFFECT_GLINT_SHIFT + EFFECTS_SHIFT;
        int[] vertices = target.vertices();
        for (int vertex = firstVertex; vertex < endVertex; vertex++) {
            int light = vertex * DynamicMesh.VERTEX_INTS + LIGHT;
            vertices[light] = vertices[light] & ~(GLINT_MASK << EFFECT_GLINT_SHIFT + EFFECTS_SHIFT)
                    | glintBits;
        }
    }

    private int packedNormal() {
        if (this.normal.x == 0 && this.normal.y == 0 && this.normal.z == 0) {
            return this.material.defaultNormal();
        }

        int packedX = Math.round(Math.clamp(this.normal.x, -1, 1) * SNORM8_MAX) & 0xFF;
        int packedY = Math.round(Math.clamp(this.normal.y, -1, 1) * SNORM8_MAX) & 0xFF;
        int packedZ = Math.round(Math.clamp(this.normal.z, -1, 1) * SNORM8_MAX) & 0xFF;
        return packedX | packedY << 8 | packedZ << 16;
    }

    private void emitPrimitive() {
        PrimitiveTopology topology = this.material.topology();
        float overlap = this.hand == null ? this.normalOffset : this.normalOffset + HAND_OVERLAP;
        if (overlap != 0 && topology == PrimitiveTopology.QUADS) {
            this.expandQuadEdges(overlap);
        }
        if (this.hand != null) {
            this.hand.project(this.primitive, this.keptVertices, this.pendingVertices);
        }

        switch (topology) {
            case QUADS -> {
                this.emitTriangle(0, 1, 2);
                this.emitTriangle(2, 3, 0);
                this.pendingVertices = 0;
            }
            case TRIANGLES -> {
                this.emitTriangle(0, 1, 2);
                this.pendingVertices = 0;
            }
            case TRIANGLE_STRIP -> {
                // Every other triangle of a strip is wound the other way.
                boolean flipped = (this.emittedStripTriangles++ & 1) != 0;
                this.emitTriangle(flipped ? 1 : 0, flipped ? 0 : 1, 2);
                this.keepVertex(1, 0);
                this.keepVertex(2, 1);
                this.keptVertices = 2;
                this.pendingVertices = 2;
            }
            case TRIANGLE_FAN -> {
                this.emitTriangle(0, 1, 2);
                this.keepVertex(2, 1);
                this.keptVertices = 2;
                this.pendingVertices = 2;
            }
            default -> throw new IllegalStateException("No triangles in " + this.material.topology());
        }
    }

    /**
     * Expands a normal-offset quad outward along its two edge directions by the same amount so adjacent faces of an
     * inflated cube (such as villager profession layers) stay sealed at corners instead of cracking open.
     */
    private void expandQuadEdges(float offset) {
        int v1 = DynamicMesh.VERTEX_INTS;
        int v2 = 2 * DynamicMesh.VERTEX_INTS;
        int v3 = 3 * DynamicMesh.VERTEX_INTS;

        float x0 = Float.intBitsToFloat(this.primitive[POSITION]);
        float y0 = Float.intBitsToFloat(this.primitive[POSITION + 1]);
        float z0 = Float.intBitsToFloat(this.primitive[POSITION + 2]);
        float x1 = Float.intBitsToFloat(this.primitive[v1 + POSITION]);
        float y1 = Float.intBitsToFloat(this.primitive[v1 + POSITION + 1]);
        float z1 = Float.intBitsToFloat(this.primitive[v1 + POSITION + 2]);
        float x2 = Float.intBitsToFloat(this.primitive[v2 + POSITION]);
        float y2 = Float.intBitsToFloat(this.primitive[v2 + POSITION + 1]);
        float z2 = Float.intBitsToFloat(this.primitive[v2 + POSITION + 2]);
        float x3 = Float.intBitsToFloat(this.primitive[v3 + POSITION]);
        float y3 = Float.intBitsToFloat(this.primitive[v3 + POSITION + 1]);
        float z3 = Float.intBitsToFloat(this.primitive[v3 + POSITION + 2]);

        float e01x = x1 - x0;
        float e01y = y1 - y0;
        float e01z = z1 - z0;
        float len01Sq = e01x * e01x + e01y * e01y + e01z * e01z;
        float scale01 = len01Sq > 1e-12f ? offset / (float) Math.sqrt(len01Sq) : 0;
        e01x *= scale01;
        e01y *= scale01;
        e01z *= scale01;

        float e03x = x3 - x0;
        float e03y = y3 - y0;
        float e03z = z3 - z0;
        float len03Sq = e03x * e03x + e03y * e03y + e03z * e03z;
        float scale03 = len03Sq > 1e-12f ? offset / (float) Math.sqrt(len03Sq) : 0;
        e03x *= scale03;
        e03y *= scale03;
        e03z *= scale03;

        this.primitive[POSITION] = Float.floatToRawIntBits(x0 - e01x - e03x);
        this.primitive[POSITION + 1] = Float.floatToRawIntBits(y0 - e01y - e03y);
        this.primitive[POSITION + 2] = Float.floatToRawIntBits(z0 - e01z - e03z);

        this.primitive[v1 + POSITION] = Float.floatToRawIntBits(x1 + e01x - e03x);
        this.primitive[v1 + POSITION + 1] = Float.floatToRawIntBits(y1 + e01y - e03y);
        this.primitive[v1 + POSITION + 2] = Float.floatToRawIntBits(z1 + e01z - e03z);

        this.primitive[v2 + POSITION] = Float.floatToRawIntBits(x2 + e01x + e03x);
        this.primitive[v2 + POSITION + 1] = Float.floatToRawIntBits(y2 + e01y + e03y);
        this.primitive[v2 + POSITION + 2] = Float.floatToRawIntBits(z2 + e01z + e03z);

        this.primitive[v3 + POSITION] = Float.floatToRawIntBits(x3 - e01x + e03x);
        this.primitive[v3 + POSITION + 1] = Float.floatToRawIntBits(y3 - e01y + e03y);
        this.primitive[v3 + POSITION + 2] = Float.floatToRawIntBits(z3 - e01z + e03z);
    }

    private void keepVertex(int from, int to) {
        System.arraycopy(this.primitive, from * DynamicMesh.VERTEX_INTS,
                this.primitive, to * DynamicMesh.VERTEX_INTS, DynamicMesh.VERTEX_INTS);
    }

    private void emitTriangle(int a, int b, int c) {
        this.mesh.addVertex(this.primitive, a * DynamicMesh.VERTEX_INTS);
        this.mesh.addVertex(this.primitive, b * DynamicMesh.VERTEX_INTS);
        this.mesh.addVertex(this.primitive, c * DynamicMesh.VERTEX_INTS);
    }
}
