package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.QuadIndexBuffer;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasCompactor;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Turns surfaces into meshes on the render thread. Writes each mesh's vertices into a staging buffer that lives for
 * one frame, copies them into device-local memory, builds the BLASes in one batch and compacts them in later frames,
 * like {@code SectionBlasManager} does for vanilla's sections. The faces of {@code GreedyMesh.LAYERS} go
 * through {@code DistantGreedyMesher} first.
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
    private static final int VERTICES_PER_QUAD = 4;
    private static final int QUAD_BYTES = SectionGeometry.VERTEX_BYTES * VERTICES_PER_QUAD;
    /** A {@code SurfaceMaterial} ordinal per quad, as in {@code SectionMaterialBuffer}. */
    private static final int MATERIAL_ID_BYTES = Character.BYTES;
    /** Where the connections of glass begin in the light word, as in {@code vertex_light_word.slang}. */
    private static final int CONNECTIONS_SHIFT = 24;
    /** The same split as {@code SectionBlas.Kind}: what rays stop at, and what they look through. */
    private static final List<List<ChunkSectionLayer>> KINDS = List.of(
            List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT), List.of(ChunkSectionLayer.TRANSLUCENT));

    /** A mesh's buffer and the staging buffer that begins with its contents. */
    private record Upload(SunflowerBuffer staging, SunflowerBuffer vertices) {
    }

    private final SunflowerVulkanContext ctx;
    private final BlasBatch batch;
    private final BlasCompactor compactor;
    private final List<Upload> uploads = new ArrayList<>();
    /** Built since the last {@link #record}, whose compacted sizes are queried after their build. */
    private final List<DistantMesh> built = new ArrayList<>();
    /** Its scratch space is that of the largest mesh so far, so {@link #clear} lets go of it. */
    private @Nullable DistantGreedyMesher mesher;

    DistantMeshBuilder(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.batch = new BlasBatch(ctx, BUILD_FLAGS, SectionGeometry.VERTEX_BYTES);
        this.compactor = new BlasCompactor(ctx, "distant BLAS (compacted)");
    }

    /** A tile away from full-detail terrain needs only one mesh of each kind. */
    List<DistantMesh> build(DistantTile tile, DistantSurface surface, DistantMaterials materials,
                            QuadIndexBuffer indices) {
        List<DistantMesh> meshes = new ArrayList<>(KINDS.size());
        this.buildKinds(tile, null, Arrays.asList(surface.faces()), materials, indices, meshes);
        return meshes;
    }

    /** Each full-detail section can arrive or leave on its own, even within one chunk column. */
    List<DistantMesh> buildSections(DistantTile tile, DistantSurface surface, DistantMaterials materials,
                                    QuadIndexBuffer indices) {
        Long2ObjectLinkedOpenHashMap<List<DistantFace>> sections = new Long2ObjectLinkedOpenHashMap<>();
        for (DistantFace face : surface.faces()) {
            long pos = SectionPos.asLong((tile.x() + face.x()) >> 4, Mth.floor(face.bottom()) >> 4,
                    (tile.z() + face.z()) >> 4);
            sections.computeIfAbsent(pos, ignored -> new ArrayList<>()).add(face);
        }

        List<DistantMesh> meshes = new ArrayList<>();
        for (Long2ObjectMap.Entry<List<DistantFace>> entry : sections.long2ObjectEntrySet()) {
            this.buildKinds(tile, SectionPos.of(entry.getLongKey()), entry.getValue(), materials, indices, meshes);
        }
        return meshes;
    }

    private void buildKinds(DistantTile tile, @Nullable SectionPos section, List<DistantFace> faces,
                            DistantMaterials materials, QuadIndexBuffer indices, List<DistantMesh> meshes) {
        if (this.mesher == null) {
            this.mesher = new DistantGreedyMesher();
        }
        DistantMaterials.Material[] looks = new DistantMaterials.Material[faces.size()];
        int[] quads = new int[ChunkSectionLayer.values().length];
        for (int i = 0; i < looks.length; i++) {
            DistantFace face = faces.get(i);
            looks[i] = materials.get(face.state(), face.direction());
            quads[looks[i].layer().ordinal()]++;
        }

        for (List<ChunkSectionLayer> kind : KINDS) {
            int quadCount = 0;
            long materialBytes = 0;
            for (ChunkSectionLayer layer : kind) {
                quadCount += quads[layer.ordinal()];
                materialBytes += this.materialBytes(quads[layer.ordinal()]);
            }
            if (quadCount == 0) {
                continue;
            }

            // The materials of each layer follow all vertices, as loadMaterial in terrain.slang reads them, and the
            // face map follows those. The indices of joined faces are for the build alone, so they stay behind in
            // the staging buffer.
            GreedyMesh greedy = null;
            for (ChunkSectionLayer layer : kind) {
                if (GreedyMesh.LAYERS.contains(layer)) {
                    greedy = this.mesher.build(faces, looks, layer, quads[layer.ordinal()]);
                }
            }

            long vertexBytes = (long) quadCount * QUAD_BYTES;
            long faceMapOffset = vertexBytes + materialBytes;
            long sizeBytes = faceMapOffset + (greedy != null ? greedy.sizeBytes() : 0);
            SunflowerBuffer staging = SunflowerBuffer.hostVisible(this.ctx, "distant vertex upload",
                    sizeBytes + (greedy != null ? greedy.indexBytes() : 0), STAGING_USAGE);
            SunflowerBuffer vertices =
                    SunflowerBuffer.deviceLocal(this.ctx, "distant vertices", sizeBytes, VERTEX_USAGE);
            ByteBuffer out = staging.mapped();
            List<SectionGeometry.Layer> layers = new ArrayList<>(kind.size());
            long[] materialAddresses = new long[kind.size()];
            int materialOffset = (int) vertexBytes;
            for (ChunkSectionLayer layer : kind) {
                int layerQuads = quads[layer.ordinal()];
                if (layerQuads == 0) {
                    continue;
                }

                materialAddresses[layers.size()] = vertices.address + materialOffset;
                int firstVertex = out.position() / SectionGeometry.VERTEX_BYTES;
                int quad = 0;
                for (int i = 0; i < looks.length; i++) {
                    if (looks[i].layer() == layer) {
                        this.write(out, faces.get(i), looks[i]);
                        out.putChar(materialOffset + quad * MATERIAL_ID_BYTES, (char) looks[i].surface().ordinal());
                        quad++;
                    }
                }
                materialOffset += this.materialBytes(layerQuads);
                layers.add(new SectionGeometry.Layer(layer, vertices.address, firstVertex, 0, layerQuads));
            }
            if (greedy != null) {
                greedy.write(out.position(Math.toIntExact(faceMapOffset)));
                greedy.writeIndices(out.position(Math.toIntExact(sizeBytes)));
            }

            AccelerationStructure structure = this.buildStructure(layers, indices, greedy, staging.address + sizeBytes);
            DistantMesh mesh = new DistantMesh(tile, section, List.copyOf(layers),
                    Arrays.copyOf(materialAddresses, layers.size()),
                    greedy != null ? vertices.address + faceMapOffset : 0, vertices, structure);
            this.uploads.add(new Upload(staging, vertices));
            this.built.add(mesh);
            meshes.add(mesh);
        }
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

    /** Shaders read two IDs at once, so every layer's start at a whole word. */
    private int materialBytes(int quadCount) {
        return Math.ceilDiv(quadCount * MATERIAL_ID_BYTES, Integer.BYTES) * Integer.BYTES;
    }

    /** One quad in the section vertex format, across from its top left corner and then down, facing out. */
    private void write(ByteBuffer out, DistantFace face, DistantMaterials.Material material) {
        TextureAtlasSprite sprite = material.sprite();
        int color = material.tinted() ? Integer.reverseBytes(face.tint() << 8 | 0xFF) : -1;
        // Block light in bits 4–7 and sky light in bits 20–23 as vanilla has them, then the tags that
        // vertex_light_word.slang reads.
        int word = (face.light() & 0xF0) | (face.light() & 0xF) << 20 | material.lightTags();
        if (material.joinsGlass()) {
            word |= face.connections() << CONNECTIONS_SHIFT;
        }

        int x = face.x();
        int z = face.z();
        int right = x + face.size();
        int back = z + face.size();
        int x0 = x, x1 = right, z0 = z, z1 = z;
        float y0 = face.top(), y1 = face.bottom();
        int dz = 0;
        switch (face.direction()) {
            case UP -> {
                y1 = face.top();
                dz = face.size();
            }
            case DOWN -> {
                y0 = face.bottom();
                z0 = z1 = back;
                dz = -face.size();
            }
            case WEST -> {
                x1 = x;
                z1 = back;
            }
            case EAST -> {
                x0 = right;
                z0 = back;
            }
            case NORTH -> {
                x0 = right;
                x1 = x;
            }
            case SOUTH -> z0 = z1 = back;
        }

        out.putFloat(x0).putFloat(y0).putFloat(z0).putInt(color);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV0()).putInt(word);
        out.putFloat(x0).putFloat(y1).putFloat(z0 + dz).putInt(color);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y1).putFloat(z1 + dz).putInt(color);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y0).putFloat(z1).putInt(color);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV0()).putInt(word);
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
        this.mesher = null;
    }

    @Override
    public void close() {
        this.clear();
        this.batch.close();
        this.compactor.close();
    }
}
