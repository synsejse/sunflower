package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.scene.GeometryFlags;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * One frame's captured triangles in the order vanilla submitted them, three vertices each, relative to the camera.
 * Runs of triangles belong to buckets, which {@link DynamicBlasBuilder} sorts them by on upload.
 */
public final class DynamicMesh {
    /** {@code DynamicVertex}: float3 position, RGBA8 colour, float2 uv, 2x int16 light, snorm8x4 normal. */
    static final int VERTEX_INTS = 8;
    static final int VERTEX_BYTES = VERTEX_INTS * Integer.BYTES;
    static final int POSITION_FLOATS = 3;
    static final int POSITION_BYTES = POSITION_FLOATS * Float.BYTES;
    static final int VERTICES_PER_TRIANGLE = 3;

    private static final int INITIAL_VERTICES = 1 << 14;

    /** Triangles that share one BLAS geometry and one {@code GeometryRecord}. */
    public record Bucket(int mask, int textureIndex, ChunkSectionLayer layer, int flags, SurfaceMaterial material) {
        public boolean needsMotion() {
            return this.mask != TlasBuilder.MASK_OUT_OF_VIEW && this.keepsPositions();
        }

        private boolean keepsPositions() {
            return (this.flags & GeometryFlags.HAND) == 0;
        }
    }

    private final Object2IntOpenHashMap<Bucket> bucketIndices = new Object2IntOpenHashMap<>();
    private final List<Bucket> buckets = new ArrayList<>();
    // Run i covers the vertices from runStarts[i] up to the next run's start.
    private final IntArrayList runBuckets = new IntArrayList();
    private final IntArrayList runStarts = new IntArrayList();

    private int[] vertices = new int[INITIAL_VERTICES * VERTEX_INTS];
    /** Where each vertex was last frame, relative to last frame's camera. */
    private float[] previousPositions = new float[INITIAL_VERTICES * POSITION_FLOATS];
    /** Last frame's positions in submission order, before matching objects and particles to this frame. */
    private float[] lastPositions = new float[INITIAL_VERTICES * POSITION_FLOATS];
    private int vertexCount;

    DynamicMesh() {
        this.bucketIndices.defaultReturnValue(-1);
    }

    /**
     * Keeps just the positions before the next capture overwrites the vertices. What is out of view may come into it.
     */
    void beginFrame() {
        if (this.vertexCount * POSITION_FLOATS > this.lastPositions.length) {
            this.lastPositions = new float[this.previousPositions.length];
        }
        for (int run = 0; run < this.runCount(); run++) {
            if (this.buckets.get(this.runBucket(run)).keepsPositions()) {
                this.readPositions(this.lastPositions, this.runStart(run), this.runEnd(run), 0, 0, 0);
            }
        }
        this.clear();
    }

    void clear() {
        this.bucketIndices.clear();
        this.buckets.clear();
        this.runBuckets.clear();
        this.runStarts.clear();
        this.vertexCount = 0;
    }

    /** Puts all triangles added from now on into this bucket. */
    void selectBucket(Bucket bucket) {
        int index = this.bucketIndices.getInt(bucket);
        if (index < 0) {
            index = this.buckets.size();
            this.buckets.add(bucket);
            this.bucketIndices.put(bucket, index);
        }

        if (!this.runBuckets.isEmpty() && this.runBuckets.topInt() == index) {
            return;
        }

        this.runBuckets.add(index);
        this.runStarts.add(this.vertexCount);
    }

    /** Copies one {@code DynamicVertex}; its previous position is missing until the object is complete. */
    void addVertex(int[] source, int offset) {
        if (this.vertexCount * VERTEX_INTS == this.vertices.length) {
            this.vertices = Arrays.copyOf(this.vertices, this.vertices.length * 2);
            this.previousPositions = Arrays.copyOf(this.previousPositions, this.previousPositions.length * 2);
        }

        System.arraycopy(source, offset, this.vertices, this.vertexCount * VERTEX_INTS, VERTEX_INTS);
        this.vertexCount++;
    }

    /** Takes last frame's positions from the same object in last frame's mesh, limbs and all. */
    void copyPreviousPositions(int firstVertex, int count, int previousFirstVertex) {
        System.arraycopy(this.lastPositions, previousFirstVertex * POSITION_FLOATS,
                this.previousPositions, firstVertex * POSITION_FLOATS, count * POSITION_FLOATS);
    }

    /** Assumes the vertices moved as one rigid body, by the opposite of this offset. */
    void offsetPreviousPositions(int firstVertex, int count, Vec3 offset) {
        this.readPositions(this.previousPositions, firstVertex, firstVertex + count,
                (float) offset.x, (float) offset.y, (float) offset.z);
    }

    private void readPositions(float[] positions, int firstVertex, int endVertex, float x, float y, float z) {
        for (int vertex = firstVertex; vertex < endVertex; vertex++) {
            int source = vertex * VERTEX_INTS;
            int target = vertex * POSITION_FLOATS;
            positions[target] = Float.intBitsToFloat(this.vertices[source]) + x;
            positions[target + 1] = Float.intBitsToFloat(this.vertices[source + 1]) + y;
            positions[target + 2] = Float.intBitsToFloat(this.vertices[source + 2]) + z;
        }
    }

    int vertexCount() {
        return this.vertexCount;
    }

    List<Bucket> buckets() {
        return this.buckets;
    }

    Bucket currentBucket() {
        return this.buckets.get(this.runBuckets.topInt());
    }

    int runCount() {
        return this.runBuckets.size();
    }

    int runBucket(int run) {
        return this.runBuckets.getInt(run);
    }

    int runStart(int run) {
        return this.runStarts.getInt(run);
    }

    int runEnd(int run) {
        return run + 1 < this.runStarts.size() ? this.runStarts.getInt(run + 1) : this.vertexCount;
    }

    /** Backing array with {@link #vertexCount()} valid vertices of {@link #VERTEX_INTS} ints. */
    int[] vertices() {
        return this.vertices;
    }

    /** Only the ranges of buckets with {@link Bucket#needsMotion()} have previous positions. */
    float[] previousPositions() {
        return this.previousPositions;
    }
}
