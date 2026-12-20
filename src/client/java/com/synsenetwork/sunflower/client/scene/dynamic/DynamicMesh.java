package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.scene.GeometryFlags;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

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
    /** Closer to the plane through the camera than this, a vertex shows up anywhere on screen. */
    private static final float MIN_CLIP_W = 1e-3f;

    /** Triangles that share one BLAS geometry and one {@code GeometryRecord}. */
    public record Bucket(int mask, int textureIndex, ChunkSectionLayer layer, int flags, SurfaceMaterial material) {
        public boolean needsMotion() {
            return this.mask != TlasBuilder.MASK_SHADOW_ONLY
                    && (this.flags & GeometryFlags.HAND) == 0;
        }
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
    /** {@link #positions} of last frame's mesh, which the ones above are copied from. */
    private float[] lastPositions = new float[INITIAL_VERTICES * POSITION_FLOATS];
    private int vertexCount;

    DynamicMesh() {
        this.bucketIndices.defaultReturnValue(-1);
    }

    /** Empties the mesh, of which the positions stay for {@link #copyPreviousPositions}. */
    void beginFrame() {
        float[] reuse = this.lastPositions;
        this.lastPositions = this.positions;
        this.positions = reuse.length == this.positions.length ? reuse : new float[this.lastPositions.length];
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
        Vector3f position = new Vector3f();
        for (int vertex = firstVertex; vertex < firstVertex + count; vertex++) {
            int offset = vertex * POSITION_FLOATS;
            transform.transformPosition(position.set(this.positions, offset)).get(this.positions, offset);
            this.vertices[vertex * VERTEX_INTS] = Float.floatToRawIntBits(position.x);
            this.vertices[vertex * VERTEX_INTS + 1] = Float.floatToRawIntBits(position.y);
            this.vertices[vertex * VERTEX_INTS + 2] = Float.floatToRawIntBits(position.z);
        }
    }

    /**
     * The pixels that these vertices span as {@code worldToClip} shows them on a display of this size, with one more
     * on each side for what covers a pixel only in part. All of the display if a vertex is behind the camera, as
     * nothing tells then where its edges lead, and {@code null} if none of it.
     */
    @Nullable HandArea screenArea(int firstVertex, int count, Matrix4fc worldToClip, int width, int height) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float leftEdge = -1;
        float rightEdge = 1;
        float triangleMin = 1;
        float triangleMax = -1;
        Vector4f clip = new Vector4f();
        for (int vertex = firstVertex; vertex < firstVertex + count; vertex++) {
            int offset = vertex * POSITION_FLOATS;
            worldToClip.transform(
                    clip.set(this.positions[offset], this.positions[offset + 1], this.positions[offset + 2], 1));
            if (clip.w < MIN_CLIP_W) {
                return new HandArea(0, 0, width, height);
            }

            float x = clip.x / clip.w;
            triangleMin = Math.min(triangleMin, x);
            triangleMax = Math.max(triangleMax, x);
            if ((vertex - firstVertex + 1) % VERTICES_PER_TRIANGLE == 0) {
                // A triangle across the middle closes the gap, even if none of its vertices lie in it.
                if (triangleMin <= 0) {
                    leftEdge = Math.max(leftEdge, triangleMax);
                }
                if (triangleMax >= 0) {
                    rightEdge = Math.min(rightEdge, triangleMin);
                }
                triangleMin = 1;
                triangleMax = -1;
            }

            minX = Math.min(minX, x);
            minY = Math.min(minY, clip.y / clip.w);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, clip.y / clip.w);
        }

        int left = Math.max((int) Math.floor((minX * 0.5f + 0.5f) * width) - 1, 0);
        int bottom = Math.max((int) Math.floor((minY * 0.5f + 0.5f) * height) - 1, 0);
        int right = Math.min((int) Math.ceil((maxX * 0.5f + 0.5f) * width) + 1, width);
        int top = Math.min((int) Math.ceil((maxY * 0.5f + 0.5f) * height) + 1, height);
        if (right <= left || top <= bottom) {
            return null;
        }

        int gapStart = (int) Math.ceil((leftEdge * 0.5f + 0.5f) * width) + 1;
        int gapEnd = (int) Math.floor((rightEdge * 0.5f + 0.5f) * width) - 1;
        return gapStart < gapEnd && gapStart >= left && gapEnd <= right
                ? new HandArea(left, bottom, right - left, top - bottom, gapStart, gapEnd)
                : new HandArea(left, bottom, right - left, top - bottom);
    }

    /** Takes last frame's positions from the same object in last frame's mesh, limbs and all. */
    void copyPreviousPositions(int firstVertex, int count, int previousFirstVertex) {
        System.arraycopy(this.lastPositions, previousFirstVertex * POSITION_FLOATS,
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
