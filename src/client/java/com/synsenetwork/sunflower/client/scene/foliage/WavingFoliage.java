package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.FoliageWind;
import com.synsenetwork.sunflower.client.data.Stretch;
import com.synsenetwork.sunflower.client.data.WavingUpdate;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.gpu.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.pipeline.AddressComputePipeline;
import com.synsenetwork.sunflower.client.scene.section.QuadIndexBuffer;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas.Kind;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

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
    /** Time constant of a plant leaning into a step, in world ticks. */
    private static final double BEND_TICKS = 1.5;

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

    private final Gpu gpu;
    private final AddressComputePipeline pipeline;
    private final BlasBatch batch;
    private final Footprints footprints = new Footprints();
    /** The {@link Stretch}es of one section after the other. */
    private final FrameBuffers stretchBuffers;
    /** Of this frame. */
    private List<Stretch> stretches = List.of();
    private double lastTicks;
    private float bendResponse;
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

    public WavingFoliage(Gpu gpu) {
        this.gpu = gpu;
        this.pipeline = new AddressComputePipeline(gpu, SHADER, WavingUpdate.SIZE_BYTES);
        this.batch = new BlasBatch(gpu, BlasBatch.Purpose.MOVING, SectionGeometry.VERTEX_BYTES);
        this.stretchBuffers = new FrameBuffers(gpu, "footprints", MAX_STRETCHES * Stretch.SIZE_BYTES,
                BufferUse.ADDRESS);
    }

    /** Finds out who walks through plants, before {@link #update} of the same frame. */
    public void beginFrame(LevelRenderState state) {
        double ticks = state.gameTime + (double) state.worldPartialTicks;
        double elapsed = ticks - this.lastTicks;
        this.lastTicks = ticks;
        if (!SunflowerConfig.HANDLER.instance().bendingPlants) {
            this.bendResponse = 1;
            this.footprints.clear();
            this.stretches = List.of();
            return;
        }

        // A pause stops the motion too. The same step takes the same time at every frame rate.
        this.bendResponse = elapsed < 0 ? 1 : (float) -Math.expm1(-elapsed / BEND_TICKS);
        this.stretches = this.footprints.follow(Minecraft.getInstance().level, state.cameraRenderState.pos,
                ticks, state.worldPartialTicks);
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
    public void update(GpuCommands commands, SectionBlasManager sections, FoliageWind wind, Vec3 camera) {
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

        this.displace(commands, updates, wind, camera);
        commands.barriers.computeToBuild();
        for (Update update : updates) {
            Moving section = update.moving;
            List<BlasBatch.Geometry> triangles = section.triangles(sections.indices());
            if (update.starts) {
                this.batch.build(section.structure, triangles, section.sizes);
            } else {
                this.batch.refit(section.structure, triangles, section.sizes);
            }
        }
        this.batch.record(commands);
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
        SunflowerBuffer vertices = SunflowerBuffer.deviceLocal(this.gpu, "waving vertices",
                (long) vertexCount * SectionGeometry.VERTEX_BYTES, BufferUse.ADDRESS, BufferUse.BUILD_INPUT);
        SunflowerBuffer lastPositions = SunflowerBuffer.deviceLocal(this.gpu, "last waving positions",
                (long) vertexCount * POSITION_BYTES, BufferUse.ADDRESS);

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
        AccelerationStructure structure = AccelerationStructure.ofTriangles(
                this.gpu, "waving BLAS", sizes.structureBytes());
        return new Moving(structure, vertices, lastPositions, layers, sizes);
    }

    private void displace(GpuCommands commands, List<Update> updates, FoliageWind wind, Vec3 camera) {
        SunflowerBuffer stretchBuffer = this.stretchBuffers.get();
        Std140Writer stretchWriter = new Std140Writer(stretchBuffer.mapped());
        int firstStretch = 0;

        this.pipeline.bind(commands);
        for (Update update : updates) {
            BlockPos section = update.rest.origin();
            int endStretch = firstStretch;
            for (Stretch stretch : this.stretches) {
                if (endStretch < MAX_STRETCHES && stretch.reaches(section)) {
                    stretch.in(section).write(stretchWriter);
                    endStretch++;
                }
            }

            Vec3 origin = Vec3.atLowerCornerOf(section).subtract(camera);
            long stretches = stretchBuffer.address + (long) firstStretch * Stretch.SIZE_BYTES;
            for (int i = 0; i < update.moving.layers.size(); i++) {
                SectionGeometry.Layer target = update.moving.layers.get(i);
                long lastPositions = update.moving.lastPositions.address + (long) target.firstVertex() * POSITION_BYTES;
                this.pipeline.dispatch(commands, new WavingUpdate(wind, origin, target.vertexCount(),
                                update.rest.layers().get(i).vertexAddress(), target.vertexAddress(), lastPositions,
                                stretches, endStretch - firstStretch, update.starts, this.bendResponse),
                        Math.ceilDiv(target.vertexCount(), VERTICES_PER_GROUP));
            }
            firstStretch = endStretch;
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
