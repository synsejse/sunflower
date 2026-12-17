package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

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
    }

    private final Object2IntOpenHashMap<Bucket> bucketIndices = new Object2IntOpenHashMap<>();
    private final List<Bucket> buckets = new ArrayList<>();
    // Run i covers the vertices from runStarts[i] up to the next run's start.
    private final IntArrayList runBuckets = new IntArrayList();
    private final IntArrayList runStarts = new IntArrayList();

    private int[] vertices = new int[INITIAL_VERTICES * VERTEX_INTS];
    /** The positions once more on their own: next frame copies them where an object kept its shape. */
    private float[] positions = new float[INITIAL_VERTICES * POSITION_FLOATS];
    /** Where each vertex was last frame, relative to last frame's camera. */
    private float[] previousPositions = new float[INITIAL_VERTICES * POSITION_FLOATS];
    private int vertexCount;

    DynamicMesh() {
        this.bucketIndices.defaultReturnValue(-1);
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
            this.positions = Arrays.copyOf(this.positions, this.positions.length * 2);
            this.previousPositions = Arrays.copyOf(this.previousPositions, this.previousPositions.length * 2);
        }

        System.arraycopy(source, offset, this.vertices, this.vertexCount * VERTEX_INTS, VERTEX_INTS);
        int position = this.vertexCount * POSITION_FLOATS;
        this.positions[position] = Float.intBitsToFloat(source[offset]);
        this.positions[position + 1] = Float.intBitsToFloat(source[offset + 1]);
        this.positions[position + 2] = Float.intBitsToFloat(source[offset + 2]);
        this.vertexCount++;
    }

    /** Moves vertices that were already written. Their normals stay as they are. */
    void transformPositions(int firstVertex, int count, Matrix4fc transform) {
        var position = new Vector3f();
        for (int vertex = firstVertex; vertex < firstVertex + count; vertex++) {
            int offset = vertex * POSITION_FLOATS;
            transform.transformPosition(position.set(this.positions, offset)).get(this.positions, offset);
            this.vertices[vertex * VERTEX_INTS] = Float.floatToRawIntBits(position.x);
            this.vertices[vertex * VERTEX_INTS + 1] = Float.floatToRawIntBits(position.y);
            this.vertices[vertex * VERTEX_INTS + 2] = Float.floatToRawIntBits(position.z);
        }
    }

    /** Takes last frame's positions from the same object in last frame's mesh, limbs and all. */
    void copyPreviousPositions(int firstVertex, int count, DynamicMesh previous, int previousFirstVertex) {
        System.arraycopy(previous.positions, previousFirstVertex * POSITION_FLOATS,
                this.previousPositions, firstVertex * POSITION_FLOATS, count * POSITION_FLOATS);
    }

    /** Assumes the vertices moved as one rigid body, by the opposite of this offset. */
    void offsetPreviousPositions(int firstVertex, int count, float x, float y, float z) {
        int end = (firstVertex + count) * POSITION_FLOATS;
        for (int i = firstVertex * POSITION_FLOATS; i < end; i += POSITION_FLOATS) {
            this.previousPositions[i] = this.positions[i] + x;
            this.previousPositions[i + 1] = this.positions[i + 1] + y;
            this.previousPositions[i + 2] = this.positions[i + 2] + z;
        }
    }

    int vertexCount() {
        return this.vertexCount;
    }

    List<Bucket> buckets() {
        return this.buckets;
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

    /** Backing array with {@link #vertexCount()} valid positions of {@link #POSITION_FLOATS} floats. */
    float[] previousPositions() {
        return this.previousPositions;
    }
}
