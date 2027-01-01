package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.data.GeometryFlags;
import com.synsenetwork.sunflower.client.data.GeometryRecord;
import com.synsenetwork.sunflower.client.data.GeometryRecords;
import com.synsenetwork.sunflower.client.data.InstanceMask;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.acceleration.AccelerationScratchBuffer;
import com.synsenetwork.sunflower.client.gpu.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.gpu.acceleration.InstancedStructure;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.scene.distant.DistantMesh;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicBlas;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicMesh;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Builds the camera-relative TLAS for each frame (preserving float precision far from world origin) and the
 * {@link GeometryRecords} through which {@code terrain.slang} decodes hit vertices. Each in-flight slot
 * keeps the block origins and layer counts together so moving the eye needn't walk the meshes again.
 */
public final class TlasBuilder implements AutoCloseable {
    // A BLAS contains at most one geometry per chunk layer. Fixed ranges keep other instances in place on edits.
    private static final int TERRAIN_STRIDE = ChunkSectionLayer.values().length;
    private static final int MIN_CAPACITY = 1024;
    private static final long NO_PREVIOUS_POSITIONS = 0;
    private static final long NO_MATERIAL_BUFFER = 0;
    private static final long NO_FACE_MAP = 0;

    /** Snapshot of the TLAS instance count and the bytes that only the GPU uses, across all in-flight slots. */
    public record Stats(int instanceCount, long structureBytes, long scratchBytes) {
    }

    /** What one frame in flight builds from. A scene that no longer fits gets a new one. */
    private static final class Slot {
        private final InstancedStructure instances;
        private final GeometryRecords records;

        // What the buffers hold from this slot's last frame, which the next one only patches.
        private @Nullable Vec3 camera;
        private long terrainRevision;
        private long foliageRevision;
        private long distantRevision;
        /** Distant meshes grow to the left of the terrain, sections and dynamic instances to the right. */
        private int terrainStart;
        private final SectionBlas[] previous;
        private final boolean[] wasMoving;
        /** Block coordinates stay integral until the camera is subtracted, even at the world border. */
        private final int[] originX;
        private final int[] originY;
        private final int[] originZ;
        private final int[] layerCounts;
        private int previousCount;

        private Slot(Gpu gpu, int instanceCapacity, int recordCapacity) {
            this.instances = new InstancedStructure(gpu, instanceCapacity);
            this.records = new GeometryRecords(gpu, recordCapacity);

            this.previous = new SectionBlas[instanceCapacity];
            this.wasMoving = new boolean[instanceCapacity];
            this.originX = new int[instanceCapacity];
            this.originY = new int[instanceCapacity];
            this.originZ = new int[instanceCapacity];
            this.layerCounts = new int[instanceCapacity];
        }

        private void close() {
            this.instances.close();
            this.records.close();
        }
    }

    private final Gpu gpu;
    private final AccelerationScratchBuffer scratch;
    /** {@code null} until a frame needs its own. */
    private final @Nullable Slot[] slots = new Slot[Gpu.FRAMES_IN_FLIGHT];
    private int lastInstanceCount;

    public TlasBuilder(Gpu gpu) {
        this.gpu = gpu;
        this.scratch = new AccelerationScratchBuffer(gpu);
    }

    /** Valid for this frame after {@link #build}. */
    public AccelerationStructure structure() {
        return this.slots[this.gpu.frameSlot()].instances.structure;
    }

    /** The {@link GeometryRecords} of this frame. */
    public SunflowerBuffer records() {
        return this.slots[this.gpu.frameSlot()].records.buffer;
    }

    public Stats stats() {
        long structureBytes = 0;
        for (Slot slot : this.slots) {
            structureBytes += slot != null ? slot.instances.structure.sizeBytes : 0;
        }
        return new Stats(this.lastInstanceCount, structureBytes, this.scratch.sizeBytes());
    }

    /** All scenes must have recorded this frame's BLAS builds. */
    public void build(GpuCommands commands, SectionBlasManager sections, WavingFoliage foliage,
                      DistantTerrain distant, DynamicScene dynamic, Vec3 camera) {
        List<DynamicBlas> dynamicBlases = dynamic.blases();
        List<DistantMesh> distantMeshes = distant.meshes();
        int terrainInstances = sections.instanceCount() + foliage.instanceCount();
        int terrainRecords = terrainInstances * TERRAIN_STRIDE;
        int distantRecords = distant.recordCount();
        int instanceCount = terrainInstances + distantMeshes.size() + dynamicBlases.size();
        int recordCount = terrainRecords + distantRecords;
        for (DynamicBlas blas : dynamicBlases) {
            recordCount += blas.geometries().size();
        }
        this.lastInstanceCount = instanceCount;

        Slot slot = this.slots[this.gpu.frameSlot()];
        if (slot == null || slot.instances.capacity < instanceCount || slot.records.capacity < recordCount) {
            if (slot != null) {
                slot.close();
            }
            int instanceCapacity = Math.max(MIN_CAPACITY, Integer.highestOneBit(instanceCount) * 2);
            // Terrain reserves fixed ranges. Dynamic records are packed after them.
            int recordCapacity = Math.max(instanceCapacity * 2, Integer.highestOneBit(recordCount) * 2);
            slot = new Slot(this.gpu, instanceCapacity, recordCapacity);
            this.slots[this.gpu.frameSlot()] = slot;
        }

        // Leave room on both sides. Rebase only when one side has used up all its space.
        if (slot.camera == null || slot.terrainStart < distantMeshes.size()
                || slot.terrainStart + terrainInstances + dynamicBlases.size() > slot.instances.capacity) {
            slot.terrainStart = distantMeshes.size() + (slot.instances.capacity - instanceCount) / 2;
            Arrays.fill(slot.previous, 0, slot.previousCount, null);
            slot.camera = null;
        }

        int first = slot.terrainStart - distantMeshes.size();
        this.writeDistant(slot, distant, first, camera);
        this.writeTerrain(slot, sections, foliage, camera);
        this.writeDynamic(slot, dynamicBlases, slot.terrainStart + terrainInstances, terrainRecords);
        slot.instances.build(commands, this.scratch, first, instanceCount);
    }

    /**
     * Writes only what changed since this slot's last frame. A section that is the same only gets its new place
     * relative to the camera, and nothing is written while the camera and the scene stand.
     */
    private void writeTerrain(Slot slot, SectionBlasManager sections, WavingFoliage foliage, Vec3 camera) {
        boolean cameraMoved = !camera.equals(slot.camera);
        boolean terrainChanged = slot.camera == null || slot.terrainRevision != sections.revision();
        boolean foliageChanged = slot.camera == null || slot.foliageRevision != foliage.revision();
        if (!cameraMoved && !terrainChanged && !foliageChanged) {
            return;
        }

        slot.terrainRevision = sections.revision();
        slot.foliageRevision = foliage.revision();
        int count = sections.instanceCount();
        int nextMoving = count;

        for (int i = 0; i < count; i++) {
            SectionBlas blas = terrainChanged ? sections.instance(i) : slot.previous[i];
            boolean replaced = slot.previous[i] != blas;
            WavingFoliage.Moving moving = null;
            if (replaced || foliageChanged || slot.wasMoving[i]) {
                moving = foliage.moving(blas);
            }
            boolean changed = replaced || slot.wasMoving[i] != (moving != null);
            if (!changed && !cameraMoved && moving == null) {
                continue;
            }

            if (replaced) {
                slot.originX[i] = blas.origin().getX();
                slot.originY[i] = blas.origin().getY();
                slot.originZ[i] = blas.origin().getZ();
                slot.layerCounts[i] = blas.layers().size();
            }
            float x = (float) (slot.originX[i] - camera.x);
            float y = (float) (slot.originY[i] - camera.y);
            float z = (float) (slot.originZ[i] - camera.z);
            int firstRecord = i * TERRAIN_STRIDE;
            int layerCount = slot.layerCounts[i];

            if (changed) {
                int mask = switch (blas.kind()) {
                    case STILL -> InstanceMask.OPAQUE;
                    // Foliage that moves has an instance of its own below.
                    case WAVING -> moving != null ? InstanceMask.NONE : InstanceMask.OPAQUE;
                    case TRANSLUCENT -> InstanceMask.TRANSLUCENT;
                };
                slot.instances.write(
                        slot.terrainStart + i, x, y, z, firstRecord, mask, false, blas.structure());
                for (int layerIndex = 0; layerIndex < layerCount; layerIndex++) {
                    SectionGeometry.Layer layer = blas.layers().get(layerIndex);
                    slot.records.write(firstRecord + layerIndex, new GeometryRecord(
                            layer.bufferAddress(), NO_PREVIOUS_POSITIONS, x, y, z, layer.firstVertex(), layer.layer(),
                            TextureTable.BLOCK_ATLAS, 0, blas.material(layerIndex), blas.materialAddress(layerIndex),
                            blas.faceMapAddress(layerIndex)));
                }

                slot.previous[i] = blas;
                slot.wasMoving[i] = moving != null;
            } else if (cameraMoved) {
                slot.instances.move(slot.terrainStart + i, x, y, z);
                slot.records.move(firstRecord, layerCount, x, y, z);
            }

            if (moving == null) {
                continue;
            }

            // What moves is refitted every frame, so it comes after the terrain, whose places stay.
            int firstMovingRecord = nextMoving * TERRAIN_STRIDE;
            slot.instances.write(slot.terrainStart + nextMoving, x, y, z, firstMovingRecord, InstanceMask.OPAQUE, false,
                    moving.structure());
            for (int layerIndex = 0; layerIndex < layerCount; layerIndex++) {
                SectionGeometry.Layer layer = moving.layers().get(layerIndex);
                slot.records.write(firstMovingRecord + layerIndex, new GeometryRecord(
                        layer.bufferAddress(), moving.lastPositions().address, x, y, z, layer.firstVertex(),
                        layer.layer(), TextureTable.BLOCK_ATLAS, GeometryFlags.WAVING, blas.material(layerIndex),
                        blas.materialAddress(layerIndex), NO_FACE_MAP));
            }
            nextMoving++;
        }

        if (nextMoving != count + foliage.instanceCount()) {
            throw new IllegalStateException("Moving foliage no longer matches the terrain");
        }

        if (count < slot.previousCount) {
            Arrays.fill(slot.previous, count, slot.previousCount, null);
        }
        slot.previousCount = count;
        slot.camera = camera;
    }

    /** Release the CPU references when the scene disappears, even if no more frames are traced. */
    public void clear() {
        for (Slot slot : this.slots) {
            if (slot == null) {
                continue;
            }
            slot.camera = null;
            Arrays.fill(slot.previous, 0, slot.previousCount, null);
            slot.previousCount = 0;
        }
        this.lastInstanceCount = 0;
    }

    /** Distant records occupy the far end of the table, independent of both terrain and dynamic counts. */
    private void writeDistant(Slot slot, DistantTerrain distant, int instance, Vec3 camera) {
        boolean unchanged = slot.camera != null && slot.distantRevision == distant.revision();
        if (unchanged && camera.equals(slot.camera)) {
            return;
        }

        slot.distantRevision = distant.revision();
        int record = slot.records.capacity - distant.recordCount();
        for (DistantMesh mesh : distant.meshes()) {
            float x = (float) (mesh.tile().x() - camera.x);
            float y = (float) -camera.y;
            float z = (float) (mesh.tile().z() - camera.z);
            if (unchanged) {
                int layers = mesh.layers().size();
                slot.instances.move(instance++, x, y, z);
                slot.records.move(record, layers, x, y, z);
                record += layers;
                continue;
            }

            int mask = mesh.translucent() ? InstanceMask.TRANSLUCENT : InstanceMask.OPAQUE;
            slot.instances.write(instance++, x, y, z, record, mask, false, mesh.structure());
            for (int layerIndex = 0; layerIndex < mesh.layers().size(); layerIndex++) {
                SectionGeometry.Layer layer = mesh.layers().get(layerIndex);
                slot.records.write(record++, new GeometryRecord(
                        layer.bufferAddress(), NO_PREVIOUS_POSITIONS, x, y, z, layer.firstVertex(), layer.layer(),
                        TextureTable.BLOCK_ATLAS, 0, SurfaceMaterial.UNKNOWN, mesh.materialAddress(layerIndex),
                        mesh.faceMapAddress(layerIndex)));
            }
        }
    }

    private void writeDynamic(Slot slot, List<DynamicBlas> dynamicBlases, int instance, int record) {
        for (DynamicBlas blas : dynamicBlases) {
            slot.instances.write(instance++, 0, 0, 0, record, blas.mask(), blas.twoSided(), blas.structure());
            for (DynamicBlas.Geometry geometry : blas.geometries()) {
                DynamicMesh.Bucket bucket = geometry.bucket();
                slot.records.write(record++, new GeometryRecord(blas.vertexAddress(),
                        bucket.needsMotion() ? blas.previousPositionAddress() : NO_PREVIOUS_POSITIONS, 0, 0, 0,
                        geometry.firstVertex(), bucket.layer(), bucket.textureIndex(), bucket.flags(),
                        bucket.material(), NO_MATERIAL_BUFFER, NO_FACE_MAP));
            }
        }
    }

    @Override
    public void close() {
        for (Slot slot : this.slots) {
            if (slot != null) {
                slot.close();
            }
        }
        this.scratch.close();
    }
}
