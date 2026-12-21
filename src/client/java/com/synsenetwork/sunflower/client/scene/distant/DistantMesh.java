package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasCompactor;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One BLAS of distant terrain: the opaque or the translucent faces of a whole tile or, where the tile meets
 * full-detail terrain, of one section. One geometry per layer, like {@code SectionBlas}. Vertices are in the section
 * vertex format, relative to the tile's origin at Y = 0, followed by the layers' materials and any face map in
 * device-local memory that the mesh owns.
 */
public final class DistantMesh implements BlasCompactor.Target, AutoCloseable {
    private final DistantTile tile;
    private final @Nullable SectionPos section;
    private final List<SectionGeometry.Layer> layers;
    /** Per layer, where its quads' {@code SurfaceMaterial} ordinals begin, 16 bits each, behind all vertices. */
    private final long[] materialAddresses;
    /** Where the face map of the {@code GreedyMesh} begins, 0 if none of its faces are joined. */
    private final long faceMapAddress;
    /** After joining faces, as built into the BLAS. */
    final int triangleCount;
    private final SunflowerBuffer vertices;
    private AccelerationStructure structure;
    private boolean closed;

    DistantMesh(DistantTile tile, @Nullable SectionPos section, List<SectionGeometry.Layer> layers,
                long[] materialAddresses, long faceMapAddress, SunflowerBuffer vertices,
                AccelerationStructure structure, int triangleCount) {
        this.tile = tile;
        this.section = section;
        this.layers = layers;
        this.materialAddresses = materialAddresses;
        this.faceMapAddress = faceMapAddress;
        this.triangleCount = triangleCount;
        this.vertices = vertices;
        this.structure = structure;
    }

    public DistantTile tile() {
        return this.tile;
    }

    /** Null for a mesh of the whole tile. */
    public @Nullable SectionPos section() {
        return this.section;
    }

    /** The geometries of the BLAS in order, all of them translucent or none. */
    public List<SectionGeometry.Layer> layers() {
        return this.layers;
    }

    public boolean translucent() {
        return this.layers.getFirst().layer().translucent();
    }

    /** For {@code loadMaterial} in {@code terrain.slang}, like {@code SectionBlas.materialAddress}. */
    public long materialAddress(int layer) {
        return this.materialAddresses[layer];
    }

    /** For {@code originalFace} in {@code ray_traversal.slang}, like {@code SectionBlas.faceMapAddress}. */
    public long faceMapAddress(int layer) {
        return GreedyMesh.LAYERS.contains(this.layers.get(layer).layer()) ? this.faceMapAddress : 0;
    }

    long sizeBytes() {
        return this.vertices.sizeBytes + this.structure.sizeBytes;
    }

    /** Replaced once when the compacted copy is ready. */
    @Override
    public AccelerationStructure structure() {
        return this.structure;
    }

    @Override
    public boolean isLive() {
        return !this.closed;
    }

    @Override
    public void compacted(AccelerationStructure structure) {
        this.structure = structure;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.vertices.close();
        this.structure.close();
    }
}
