package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.QuadIndexBuffer;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasCompactor;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns what {@link DistantMesher} made into meshes on the render thread. Copies each mesh's contents into a staging
 * buffer that lives for one frame and from there into device-local memory, builds the BLASes in one batch and compacts
 * them in later frames, like {@code SectionBlasManager} does for vanilla's sections.
 */
final class DistantMeshBuilder implements AutoCloseable {
    private static final int BUILD_FLAGS =
            KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                    | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR;
    private static final int VERTEX_USAGE = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
            | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT
            | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
    /** The build reads the indices of joined faces from the end of the staging buffer. */
    private static final int STAGING_USAGE = VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
            | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

    /** A mesh's buffer and the staging buffer that begins with its contents. */
    private record Upload(SunflowerBuffer staging, SunflowerBuffer vertices) {
    }

    private final SunflowerVulkanContext ctx;
    private final BlasBatch batch;
    private final BlasCompactor compactor;
    private final List<Upload> uploads = new ArrayList<>();
    /** Built since the last {@link #record}, whose compacted sizes are queried after their build. */
    private final List<DistantMesh> built = new ArrayList<>();

    DistantMeshBuilder(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.batch = new BlasBatch(ctx, BUILD_FLAGS, SectionGeometry.VERTEX_BYTES);
        this.compactor = new BlasCompactor(ctx, "distant BLAS (compacted)");
    }

    /** A mesh for each of the tile's geometries, whose uploads and builds {@link #record} records. */
    List<DistantMesh> build(DistantTile tile, List<DistantGeometry> geometries, QuadIndexBuffer indices) {
        List<DistantMesh> meshes = new ArrayList<>(geometries.size());
        for (DistantGeometry geometry : geometries) {
            ByteBuffer contents = geometry.bytes();
            SunflowerBuffer staging = SunflowerBuffer.hostVisible(this.ctx, "distant vertex upload",
                    contents.limit(), STAGING_USAGE);
            SunflowerBuffer vertices = SunflowerBuffer.deviceLocal(this.ctx, "distant vertices",
                    geometry.uploadBytes(), VERTEX_USAGE);
            staging.mapped().put(0, contents, 0, contents.limit());

            List<SectionGeometry.Layer> layers = new ArrayList<>(geometry.parts().size());
            long[] materialAddresses = new long[geometry.parts().size()];
            for (DistantGeometry.Part part : geometry.parts()) {
                materialAddresses[layers.size()] = vertices.address + part.materialOffset();
                layers.add(new SectionGeometry.Layer(part.layer(), vertices.address, part.firstVertex(), 0,
                        part.quadCount()));
            }

            GreedyMesh greedy = geometry.greedy();
            AccelerationStructure structure = this.buildStructure(layers, indices, greedy,
                    staging.address + geometry.uploadBytes());
            DistantMesh mesh = new DistantMesh(tile, geometry.section(), List.copyOf(layers), materialAddresses,
                    greedy != null ? vertices.address + geometry.faceMapOffset() : 0, vertices, structure);
            this.uploads.add(new Upload(staging, vertices));
            this.built.add(mesh);
            meshes.add(mesh);
        }
        return meshes;
    }

    /**
     * Adds a BLAS of these layers to the batch.
     *
     * @param greedy             the rectangles of the one layer that has any, {@code null} without one
     * @param greedyIndexAddress where the build finds the indices of {@code greedy}
     */
    private AccelerationStructure buildStructure(List<SectionGeometry.Layer> layers, QuadIndexBuffer indices,
                                                 @Nullable GreedyMesh greedy, long greedyIndexAddress) {
        List<BlasBatch.Geometry> triangles = new ArrayList<>(layers.size());
        for (SectionGeometry.Layer layer : layers) {
            triangles.add(greedy != null && GreedyMesh.LAYERS.contains(layer.layer())
                    ? layer.triangles(greedy, greedyIndexAddress)
                    : layer.triangles(indices));
        }

        BlasBatch.Sizes sizes = this.batch.measure(triangles);
        AccelerationStructure structure = new AccelerationStructure(this.ctx, "distant BLAS",
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, sizes.structureBytes());
        this.batch.build(structure, triangles, sizes);
        return structure;
    }

    /** Records the copies of compacted BLASes from earlier frames. Before this frame's builds, like the sections. */
    boolean compactReady(VkCommandBuffer cb) {
        return this.compactor.compactReady(cb);
    }

    /** Records this frame's uploads and builds, and the queries of their compacted sizes. */
    void record(VkCommandBuffer cb) {
        if (this.built.isEmpty()) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            for (DistantMeshBuilder.Upload upload : this.uploads) {
                // Without the indices behind them.
                region.size(upload.vertices.sizeBytes);
                VK12.vkCmdCopyBuffer(cb, upload.staging.handle, upload.vertices.handle, region);
                upload.staging.close();
            }
        }
        this.uploads.clear();
        this.ctx.barriers.copyToBuild(cb);

        this.ctx.profiler.count("distant BLAS builds", this.built.size());
        this.batch.record(cb);
        this.ctx.barriers.buildToBuild(cb);
        this.compactor.enqueue(cb, this.built);
        this.built.clear();
    }

    /** Forgets what hasn't been recorded. The owners close the meshes. */
    void clear() {
        this.uploads.forEach(upload -> upload.staging.close());
        this.uploads.clear();
        this.built.clear();
        this.batch.clear();
        this.compactor.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.batch.close();
        this.compactor.close();
    }
}
