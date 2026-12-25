package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.section.QuadIndexBuffer;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas.Kind;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.pipeline.AddressComputePipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Moves the foliage near the camera in the wind, and bends plants aside for whoever walks through them. Each frame a
 * shader copies those vertices out of vanilla's buffers, displaced, and their BLASes are refitted around them;
 * everything further away keeps its resting {@link SectionBlas}.
 *
 * <p>Frames in flight share one copy, because the barriers around it order all of them on the same queue.
 */
public final class WavingFoliage implements AutoCloseable {
    private static final String SHADER = "foliage/waving_update_pass";
    /** Of {@code WavingUpdate} in {@code waving_update_pass.slang}. */
    private static final int PUSH_CONSTANT_BYTES = FoliageWind.SIZE_BYTES + 56;

    private static final int VERTICES_PER_GROUP = 64;
    /** Of a {@code float3}. */
    private static final int POSITION_BYTES = 12;
    /** Waves have faded out at this distance, {@code WAVE_END} in {@code waving.slang}. */
    private static final double REACH_BLOCKS = 48;
    /** How much further away a section has to be to stop than to start, so that none keeps switching. */
    private static final double HYSTERESIS_BLOCKS = 8;
    private static final int MAX_QUADS = 1 << 18;
    private static final int MAX_STARTS_PER_FRAME = 24;
    /** In all sections together. Those farthest from the camera go without if there are more. */
    private static final int MAX_STRETCHES = 1024;

    private static final int BUILD_FLAGS =
            KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                    | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR;

    /** Snapshot of how much moves and the GPU bytes held for it. */
    public record Stats(int sectionCount, long triangleCount, long bytes) {
    }

    /**
     * A section's foliage in motion.
     *
     * @param lastPositions a {@code float3} from the section's corner for each vertex: where it was in the last frame
     * @param layers        those of its {@link SectionBlas}, but in {@code vertices}
     */
    public record Moving(AccelerationStructure structure, SunflowerBuffer vertices, SunflowerBuffer lastPositions,
                         List<SectionGeometry.Layer> layers, BlasBatch.Sizes sizes) {
        private List<BlasBatch.Geometry> triangles(QuadIndexBuffer indices) {
            return this.layers.stream().map(layer -> layer.triangles(indices)).toList();
        }

        private void close() {
            this.structure.close();
            this.vertices.close();
            this.lastPositions.close();
        }
    }

    private record Candidate(SectionBlas blas, double distance) {
    }

    /** @param starts whether the structure has never been built, so there is nothing to refit yet */
    private record Update(SectionBlas rest, Moving moving, boolean starts) {
    }

    private final SunflowerVulkanContext ctx;
    private final AddressComputePipeline pipeline;
    private final BlasBatch batch;
    private final Footprints footprints = new Footprints();
    /** The {@link Footprints.Stretch}es of one section after the other. */
    private final FrameBuffers stretchBuffers;
    /** Of this frame. */
    private List<Footprints.Stretch> stretches = List.of();
    /** By {@link SectionBlas#layers()}, the one part of it that compaction doesn't replace. */
    private Map<List<SectionGeometry.Layer>, Moving> moving = new IdentityHashMap<>();
    private long revision;
    /**
     * The last pick, for as long as the camera stays where it was and the terrain as it was, see {@link #reselect}.
     * Empty with a {@code null} camera if the next frame has to pick again.
     */
    private List<Update> settled = List.of();
    private @Nullable Vec3 settledCamera;
    private long settledTerrainRevision;

    public WavingFoliage(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.pipeline = new AddressComputePipeline(ctx, SHADER, PUSH_CONSTANT_BYTES);
        this.batch = new BlasBatch(ctx, BUILD_FLAGS, SectionGeometry.VERTEX_BYTES);
        this.stretchBuffers = new FrameBuffers(ctx, "footprints", MAX_STRETCHES * Footprints.Stretch.SIZE_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
    }

    /** Finds out who walks through plants, before {@link #update} of the same frame. */
    public void beginFrame(LevelRenderState state) {
        if (!SunflowerConfig.HANDLER.instance().bendingPlants) {
            this.footprints.clear();
            this.stretches = List.of();
            return;
        }

        this.stretches = this.footprints.follow(Minecraft.getInstance().level, state.cameraRenderState.pos,
                state.gameTime + (double) state.worldPartialTicks, state.worldPartialTicks);
    }

    /** What to trace in place of a section's BLAS this frame, or {@code null} if it is at rest. */
    public @Nullable Moving moving(SectionBlas blas) {
        return blas.kind() == Kind.WAVING ? this.moving.get(blas.layers()) : null;
    }

    public int instanceCount() {
        return this.moving.size();
    }

    /** Changes whenever other foliage moves than before, or a structure of it is new. */
    public long revision() {
        return this.revision;
    }

    public Stats stats() {
        long triangleCount = 0;
        long bytes = this.batch.scratchBytes();
        for (Moving section : this.moving.values()) {
            bytes += section.structure.sizeBytes + section.vertices.sizeBytes + section.lastPositions.sizeBytes;
            for (SectionGeometry.Layer layer : section.layers) {
                triangleCount += layer.triangleCount();
            }
        }
        return new Stats(this.moving.size(), triangleCount, bytes);
    }

    /** Records this frame's movement. Requires an updated {@code sections} and a barrier before the TLAS build. */
    public void update(VkCommandBuffer cb, int frame, SectionBlasManager sections, FoliageWind wind, Vec3 camera) {
        if (wind.isStill() && !SunflowerConfig.HANDLER.instance().bendingPlants) {
            this.clear();
            return;
        }

        boolean isSettled = camera.equals(this.settledCamera)
                && this.settledTerrainRevision == sections.revision();
        List<Update> updates = isSettled ? this.settled : this.reselect(sections, camera);
        if (updates.isEmpty()) {
            return;
        }

        this.displace(cb, frame, updates, wind, camera);
        this.ctx.barriers.computeToBuild(cb);
        for (Update update : updates) {
            Moving section = update.moving;
            List<BlasBatch.Geometry> triangles = section.triangles(sections.indices());
            if (update.starts) {
                this.batch.build(section.structure, triangles, section.sizes);
            } else {
                this.batch.refit(section.structure, triangles, section.sizes);
            }
        }
        this.batch.record(cb);
    }

    /**
     * Picks anew what moves, and frees what no longer does. The pick only counts as settled once it has changed
     * nothing: after a change, the next one may let more foliage start, or prefer what has just begun to move.
     */
    private List<Update> reselect(SectionBlasManager sections, Vec3 camera) {
        List<Update> updates = this.select(sections, camera);
        Map<List<SectionGeometry.Layer>, Moving> next = new IdentityHashMap<>();
        boolean starts = false;
        for (Update update : updates) {
            next.put(update.rest.layers(), update.moving);
            starts |= update.starts;
        }
        this.moving.forEach((layers, section) -> {
            if (!next.containsKey(layers)) {
                section.close();
            }
        });

        boolean changed = starts || next.size() != this.moving.size();
        this.moving = next;
        this.settledTerrainRevision = sections.revision();
        if (changed) {
            this.revision++;
            this.settled = List.of();
            this.settledCamera = null;
        } else {
            this.settled = updates;
            this.settledCamera = camera;
        }
        return updates;
    }

    /** Picks the nearest foliage, preferring what moves already. */
    private List<Update> select(SectionBlasManager sections, Vec3 camera) {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < sections.instanceCount(); i++) {
            SectionBlas blas = sections.instance(i);
            if (blas.kind() != Kind.WAVING) {
                continue;
            }

            double distance = this.distance(blas.origin(), camera)
                    - (this.moving.containsKey(blas.layers()) ? HYSTERESIS_BLOCKS : 0);
            if (distance < REACH_BLOCKS) {
                candidates.add(new Candidate(blas, distance));
            }
        }
        candidates.sort(Comparator.comparingDouble(Candidate::distance));

        List<Update> updates = new ArrayList<>();
        int quadCount = 0;
        int starts = 0;
        for (Candidate candidate : candidates) {
            SectionBlas blas = candidate.blas;
            for (SectionGeometry.Layer layer : blas.layers()) {
                quadCount += layer.quadCount();
            }
            if (quadCount > MAX_QUADS) {
                break;
            }

            Moving existing = this.moving.get(blas.layers());
            if (existing != null) {
                updates.add(new Update(blas, existing, false));
            } else if (starts++ < MAX_STARTS_PER_FRAME) {
                updates.add(new Update(blas, this.create(sections, blas), true));
            }
        }
        return updates;
    }

    /** From the camera to the nearest point of a section. */
    private double distance(BlockPos origin, Vec3 camera) {
        double x = camera.x - Math.clamp(camera.x, origin.getX(), origin.getX() + SectionPos.SECTION_SIZE);
        double y = camera.y - Math.clamp(camera.y, origin.getY(), origin.getY() + SectionPos.SECTION_SIZE);
        double z = camera.z - Math.clamp(camera.z, origin.getZ(), origin.getZ() + SectionPos.SECTION_SIZE);
        return Math.sqrt(Mth.lengthSquared(x, y, z));
    }

    private Moving create(SectionBlasManager sections, SectionBlas rest) {
        int vertexCount = rest.layers().stream().mapToInt(SectionGeometry.Layer::vertexCount).sum();
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        SunflowerBuffer vertices = SunflowerBuffer.deviceLocal(
                this.ctx, "waving vertices", (long) vertexCount * SectionGeometry.VERTEX_BYTES, usage);
        SunflowerBuffer lastPositions = SunflowerBuffer.deviceLocal(this.ctx, "last waving positions",
                (long) vertexCount * POSITION_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);

        List<SectionGeometry.Layer> layers = new ArrayList<>(rest.layers().size());
        int firstVertex = 0;
        for (SectionGeometry.Layer layer : rest.layers()) {
            layers.add(new SectionGeometry.Layer(
                    layer.layer(), vertices.address, firstVertex, layer.firstQuad(), layer.quadCount()));
            firstVertex += layer.vertexCount();
        }

        List<BlasBatch.Geometry> triangles =
                layers.stream().map(layer -> layer.triangles(sections.indices())).toList();
        BlasBatch.Sizes sizes = this.batch.measure(triangles);
        AccelerationStructure structure = new AccelerationStructure(this.ctx, "waving BLAS",
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, sizes.structureBytes());
        return new Moving(structure, vertices, lastPositions, layers, sizes);
    }

    private void displace(VkCommandBuffer cb, int frame, List<Update> updates, FoliageWind wind, Vec3 camera) {
        SunflowerBuffer stretchBuffer = this.stretchBuffers.get(frame);
        Std140Writer stretchWriter = new Std140Writer(stretchBuffer.mapped());
        int firstStretch = 0;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Mirrored by WavingUpdate in waving_update_pass.slang. The wind is the same for all.
            ByteBuffer push = stack.malloc(16, PUSH_CONSTANT_BYTES);
            wind.write(new Std140Writer(push));

            this.pipeline.bind(cb);
            for (Update update : updates) {
                BlockPos origin = update.rest.origin();
                push.putFloat(FoliageWind.SIZE_BYTES, (float) (origin.getX() - camera.x))
                        .putFloat(FoliageWind.SIZE_BYTES + 4, (float) (origin.getY() - camera.y))
                        .putFloat(FoliageWind.SIZE_BYTES + 8, (float) (origin.getZ() - camera.z));

                int endStretch = firstStretch;
                for (Footprints.Stretch stretch : this.stretches) {
                    if (endStretch < MAX_STRETCHES && stretch.reaches(origin)) {
                        stretch.write(stretchWriter, origin);
                        endStretch++;
                    }
                }
                push.putLong(FoliageWind.SIZE_BYTES + 40,
                                stretchBuffer.address + (long) firstStretch * Footprints.Stretch.SIZE_BYTES)
                        .putInt(FoliageWind.SIZE_BYTES + 48, endStretch - firstStretch);
                firstStretch = endStretch;

                for (int i = 0; i < update.moving.layers.size(); i++) {
                    SectionGeometry.Layer target = update.moving.layers.get(i);
                    push.putInt(FoliageWind.SIZE_BYTES + 12, target.vertexCount())
                            .putLong(FoliageWind.SIZE_BYTES + 16, update.rest.layers().get(i).vertexAddress())
                            .putLong(FoliageWind.SIZE_BYTES + 24, target.vertexAddress())
                            .putLong(FoliageWind.SIZE_BYTES + 32, update.moving.lastPositions.address
                                    + (long) target.firstVertex() * POSITION_BYTES)
                            .putInt(FoliageWind.SIZE_BYTES + 52, update.starts ? 1 : 0);
                    this.pipeline.dispatch(
                            cb, push, (target.vertexCount() + VERTICES_PER_GROUP - 1) / VERTICES_PER_GROUP);
                }
            }
        }
    }

    /** Lets everything come to rest, as {@link SectionBlasManager#clear} has to as well. */
    public void clear() {
        this.settled = List.of();
        this.settledCamera = null;
        this.footprints.clear();
        if (this.moving.isEmpty()) {
            return;
        }

        this.revision++;
        this.moving.values().forEach(Moving::close);
        this.moving.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.stretchBuffers.close();
        this.batch.close();
        this.pipeline.close();
    }
}
