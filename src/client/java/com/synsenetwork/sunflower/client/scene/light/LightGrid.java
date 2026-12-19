package com.synsenetwork.sunflower.client.scene.light;

import com.synsenetwork.sunflower.client.scene.light.BlockEmitters.Emitter;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * All light-emitting blocks around the camera, in a GPU buffer that {@code light_grid.slang} draws lights from. Blocks
 * are looked up again whenever vanilla replaces their section's mesh. Render thread only, except for
 * {@link #sectionChanged}.
 */
public final class LightGrid implements AutoCloseable {
    /** Emitter count of the current grid and GPU buffer bytes across all in-flight slots. */
    public record Stats(int emitterCount, long bufferBytes) {
    }

    /** The light of an item in the player's hand. Moves too much to be part of the grid. */
    public record HeldLight(Vec3 position, Vector3fc radiance, float range) {
    }

    private static final int SIZE_X = LightGridBuilder.CELLS_X * LightGridBuilder.CELL_BLOCKS;
    private static final int SIZE_Y = LightGridBuilder.CELLS_Y * LightGridBuilder.CELL_BLOCKS;
    private static final int SIZE_Z = LightGridBuilder.CELLS_Z * LightGridBuilder.CELL_BLOCKS;
    /** How far the camera may get from the middle before the grid moves along. */
    private static final int MAX_DRIFT_BLOCKS = LightGridBuilder.CELL_BLOCKS;
    /** Reading sections may take this long per frame. Only lava-filled ones take any time worth mentioning. */
    private static final long SCAN_BUDGET_NS = 1_000_000;
    private static final Vec3 HELD_OFFSET = new Vec3(0, -0.3, 0);
    private static final double HELD_FORWARD = 0.4;

    private final SunflowerVulkanContext ctx;
    private final BlockEmitters blockEmitters;
    private final EntityLights entityLights;
    /** Filled by vanilla's mesh workers as well as the render thread. */
    private final Queue<Long> changes = new ConcurrentLinkedQueue<>();
    private final LongLinkedOpenHashSet unread = new LongLinkedOpenHashSet();
    /** Only sections with emitters in them. */
    private final Long2ObjectMap<LightGridBuilder.Section> sections = new Long2ObjectOpenHashMap<>();
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** What {@link #buffers} hold. */
    private final LightGridBuilder.Grid[] uploaded = new LightGridBuilder.Grid[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private Level level;
    private @Nullable CompletableFuture<LightGridBuilder.Grid> building;
    private LightGridBuilder.@Nullable Grid grid;
    private @Nullable HeldLight heldLight;
    private BlockPos center = BlockPos.ZERO;
    private boolean outdated;

    public LightGrid(SunflowerVulkanContext ctx, BlockEmitters blockEmitters, EntityLights entityLights) {
        this.ctx = ctx;
        this.blockEmitters = blockEmitters;
        this.entityLights = entityLights;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = this.allocate(LightGridBuilder.HEADER_WORDS * Integer.BYTES);
        }
    }

    /** Records that blocks in a section may have changed. Safe to call from any thread. */
    public void sectionChanged(long sectionNode) {
        this.changes.add(sectionNode);
    }

    public SunflowerBuffer buffer(int frame) {
        return this.buffers[frame];
    }

    /** The grid's corner with the smallest coordinates, or {@code null} as long as there is no grid for this world. */
    public @Nullable BlockPos origin() {
        return this.grid != null ? this.grid.origin() : null;
    }

    /** What the player lights up by holding it. */
    public @Nullable HeldLight heldLight() {
        return this.heldLight;
    }

    public Stats stats() {
        long bytes = 0;
        for (SunflowerBuffer buffer : this.buffers) {
            bytes += buffer.sizeBytes;
        }
        return new Stats(this.grid != null ? this.grid.emitterCount() : 0, bytes);
    }

    /** Catches up with changed sections and the camera. The grid itself is built in the background. */
    public void update(LocalPlayer player, float partialTicks, Vec3 camera, int frame) {
        if (player.level() != this.level) {
            this.clear();
            this.level = player.level();
        }
        boolean heldLightBefore = this.heldLight != null;
        this.heldLight = this.findHeldLight(player, partialTicks);

        Long changed;
        while ((changed = this.changes.poll()) != null) {
            this.unread.add(changed.longValue());
        }
        long deadlineNs = System.nanoTime() + SCAN_BUDGET_NS;
        while (!this.unread.isEmpty() && System.nanoTime() < deadlineNs) {
            this.read(this.unread.removeFirstLong());
        }

        // Only then can light_grid.slang tell what was there last frame.
        boolean replaced = false;
        if (this.building != null && this.building.isDone()) {
            replaced = this.grid != null;
            this.grid = this.building.join();
            this.building = null;
        }
        boolean drifted = Math.abs(camera.x - this.center.getX()) > MAX_DRIFT_BLOCKS
                || Math.abs(camera.y - this.center.getY()) > MAX_DRIFT_BLOCKS
                || Math.abs(camera.z - this.center.getZ()) > MAX_DRIFT_BLOCKS;
        if (this.building == null && (this.outdated || drifted || this.grid == null)) {
            this.startBuilding(camera);
        }

        if (this.grid != null && this.uploaded[frame] != this.grid) {
            this.upload(frame);
        }
        this.buffers[frame].mapped()
                .putInt(LightGridBuilder.NEW_GRID_WORD * Integer.BYTES, replaced ? 1 : 0)
                .putInt(LightGridBuilder.NEW_HELD_LIGHT_WORD * Integer.BYTES,
                        this.heldLight != null && !heldLightBefore ? 1 : 0);
    }

    private @Nullable HeldLight findHeldLight(LocalPlayer player, float partialTicks) {
        if (player.isSpectator()) {
            return null;
        }

        for (InteractionHand hand : InteractionHand.values()) {
            EntityLights.Glow glow = this.entityLights.glowOf(player.getItemInHand(hand));
            if (glow == null) {
                continue;
            }

            Vec3 position = player.getEyePosition(partialTicks)
                    .add(player.getViewVector(partialTicks).scale(HELD_FORWARD)).add(HELD_OFFSET);
            return new HeldLight(position, glow.radiance(), glow.range());
        }
        return null;
    }

    private void read(long node) {
        LightGridBuilder.Section section = this.findEmitters(node);
        LightGridBuilder.Section previous = section != null
                ? this.sections.put(node, section)
                : this.sections.remove(node);
        this.outdated |= section != null || previous != null;
    }

    private LightGridBuilder.@Nullable Section findEmitters(long node) {
        int y = SectionPos.y(node);
        var chunk = this.level.getChunk(SectionPos.x(node), SectionPos.z(node), ChunkStatus.FULL, false);
        if (chunk == null || y < this.level.getMinSectionY() || y > this.level.getMaxSectionY()) {
            return null;
        }

        LevelChunkSection section = chunk.getSection(this.level.getSectionIndexFromSectionY(y));
        // Asks the palette, not the blocks, which settles it for nearly all sections.
        if (section.hasOnlyAir() || !section.maybeHas(state -> state.getLightEmission() > 0)) {
            return null;
        }

        BlockPos origin = SectionPos.of(node).origin();
        List<BlockPos> blocks = new ArrayList<>();
        List<Emitter> emitters = new ArrayList<>();
        for (int i = 0; i < SectionPos.SECTION_BLOCK_COUNT; i++) {
            int x = i & SectionPos.SECTION_MASK;
            int z = i >> SectionPos.SECTION_BITS & SectionPos.SECTION_MASK;
            int blockY = i >> 2 * SectionPos.SECTION_BITS;
            BlockState state = section.getBlockState(x, blockY, z);
            if (state.getLightEmission() == 0) {
                continue;
            }

            Emitter emitter = this.blockEmitters.of(state);
            if (emitter.buriable() && this.isBuried(section, origin, state, x, blockY, z)) {
                continue;
            }

            blocks.add(new BlockPos(x, blockY, z));
            emitters.add(emitter);
        }
        return blocks.isEmpty() ? null : new LightGridBuilder.Section(origin, blocks, emitters);
    }

    /** Whether nothing can see the block, like most of a lava lake. */
    private boolean isBuried(LevelChunkSection section, BlockPos origin, BlockState state, int x, int y, int z) {
        for (Direction side : Direction.values()) {
            int sideX = x + side.getStepX();
            int sideY = y + side.getStepY();
            int sideZ = z + side.getStepZ();
            boolean inside = ((sideX | sideY | sideZ) & ~SectionPos.SECTION_MASK) == 0;
            BlockState neighbor = inside
                    ? section.getBlockState(sideX, sideY, sideZ)
                    : this.level.getBlockState(origin.offset(sideX, sideY, sideZ));
            // Void air is a chunk that isn't loaded yet. This section gets a new mesh, and so another look, when it is.
            if (!neighbor.isSolidRender() && neighbor.getBlock() != state.getBlock() && !neighbor.is(Blocks.VOID_AIR)) {
                return false;
            }
        }
        return true;
    }

    private void startBuilding(Vec3 camera) {
        this.center = BlockPos.containing(camera);
        this.outdated = false;
        int cellBlocks = LightGridBuilder.CELL_BLOCKS;
        BlockPos origin = new BlockPos(
                Math.floorDiv(this.center.getX() - SIZE_X / 2 + cellBlocks / 2, cellBlocks) * cellBlocks,
                Math.floorDiv(this.center.getY() - SIZE_Y / 2 + cellBlocks / 2, cellBlocks) * cellBlocks,
                Math.floorDiv(this.center.getZ() - SIZE_Z / 2 + cellBlocks / 2, cellBlocks) * cellBlocks);

        List<LightGridBuilder.Section> nearby = new ArrayList<>();
        this.sections.values().removeIf(section -> !this.level.hasChunk(
                SectionPos.blockToSectionCoord(section.origin().getX()),
                SectionPos.blockToSectionCoord(section.origin().getZ())));
        for (LightGridBuilder.Section section : this.sections.values()) {
            BlockPos offset = section.origin().subtract(origin);
            if (offset.getX() > -SectionPos.SECTION_SIZE && offset.getX() < SIZE_X
                    && offset.getY() > -SectionPos.SECTION_SIZE && offset.getY() < SIZE_Y
                    && offset.getZ() > -SectionPos.SECTION_SIZE && offset.getZ() < SIZE_Z) {
                nearby.add(section);
            }
        }
        this.building = CompletableFuture.supplyAsync(
                new LightGridBuilder(origin, nearby, this.grid)::build, Util.backgroundExecutor());
    }

    private void upload(int frame) {
        int[] words = this.grid.words();
        long neededBytes = (long) words.length * Integer.BYTES;
        if (this.buffers[frame].sizeBytes < neededBytes) {
            this.buffers[frame].close();
            this.buffers[frame] = this.allocate(Long.highestOneBit(neededBytes) * 2);
        }

        this.buffers[frame].mapped().asIntBuffer().put(words);
        this.uploaded[frame] = this.grid;
    }

    private SunflowerBuffer allocate(long sizeBytes) {
        return SunflowerBuffer.hostVisible(this.ctx, "light grid", sizeBytes, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
    }

    /**
     * Forgets all blocks. Sections that have changed but weren't read yet stay queued, as some may already be those of
     * the next world; a section that is gone simply has no blocks.
     */
    public void clear() {
        this.level = null;
        this.heldLight = null;
        Arrays.fill(this.uploaded, null);
        this.sections.clear();
        this.building = null;
        this.grid = null;
        this.outdated = false;
    }

    @Override
    public void close() {
        this.clear();
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
