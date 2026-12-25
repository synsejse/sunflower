package com.synsenetwork.sunflower.client.scene.light;

import com.synsenetwork.sunflower.client.scene.light.BlockEmitters.Emitter;
import com.synsenetwork.sunflower.client.scene.section.SectionUpload;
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
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.util.ArrayList;
import java.util.Objects;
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
    /** Emitter count of the current grid and its GPU buffer size. */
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
    /** To the side of the hand that holds the item, so that things cast shadows past themselves and not behind them. */
    private static final double HELD_SIDEWAYS = 0.35;
    /** How far the light of a held item stays away from a wall that the player leans against, in blocks. */
    private static final double HELD_WALL_GAP = 0.2;

    private final SunflowerVulkanContext ctx;
    private final BlockEmitters blockEmitters;
    private final EntityLights entityLights;
    /** Filled by vanilla's mesh workers as well as the render thread. */
    private final Queue<Long> changes = new ConcurrentLinkedQueue<>();
    private final LongLinkedOpenHashSet unread = new LongLinkedOpenHashSet();
    /** Only sections with emitters in them. */
    private final Long2ObjectMap<LightGridBuilder.Section> sections = new Long2ObjectOpenHashMap<>();
    /** One buffer for each grid, written once, so that a frame in flight keeps the grid it was recorded with. */
    private SunflowerBuffer buffer;
    /** Whether this frame's grid is another one than the previous frame's. */
    private boolean replaced;
    /** Counts the grids. */
    private long revision;
    /** Whether the hand holds a light that it did not hold in the previous frame. */
    private boolean newHeldLight;
    private Level level;
    /** Never handed to another worker until its output is in a staging page. */
    private @Nullable LightGridBuilder builder;
    private @Nullable CompletableFuture<LightGridBuilder.Upload> building;
    private LightGridBuilder.@Nullable Upload pending;
    private LightGridBuilder.@Nullable Grid grid;
    private @Nullable HeldLight heldLight;
    /** Where the camera was when the last build started, and the corner of the grid that it builds. */
    private BlockPos center = BlockPos.ZERO;
    private BlockPos nextOrigin = BlockPos.ZERO;
    private boolean outdated;

    public LightGrid(SunflowerVulkanContext ctx, BlockEmitters blockEmitters, EntityLights entityLights) {
        this.ctx = ctx;
        this.blockEmitters = blockEmitters;
        this.entityLights = entityLights;
        this.buffer = this.allocate(LightGridBuilder.HEADER_WORDS * Integer.BYTES);
    }

    /** Records that blocks in a section may have changed. Safe to call from any thread. */
    public void sectionChanged(long sectionNode) {
        this.changes.add(sectionNode);
    }

    public SunflowerBuffer buffer() {
        return this.buffer;
    }

    public boolean replaced() {
        return this.replaced;
    }

    /** Changes with every new grid. */
    public long revision() {
        return this.revision;
    }

    public boolean newHeldLight() {
        return this.newHeldLight;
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
        return new Stats(this.grid != null ? this.grid.emitterCount() : 0, this.buffer.sizeBytes);
    }

    /**
     * Catches up with changed sections and the camera. The grid itself is built in the background.
     *
     * @param showsPlayer whether what the player holds may light anything
     * @param turnDegrees {@code PhotoPlayer.turnDegrees}
     */
    public void update(LocalPlayer player, float partialTicks, boolean showsPlayer, float turnDegrees) {
        if (player.level() != this.level) {
            this.clear();
            this.level = player.level();
        }

        boolean heldLightBefore = this.heldLight != null;
        this.heldLight = showsPlayer ? this.findHeldLight(player, partialTicks, turnDegrees) : null;

        Long changed;
        while ((changed = this.changes.poll()) != null) {
            this.unread.add(changed.longValue());
        }

        long deadlineNs = System.nanoTime() + SCAN_BUDGET_NS;
        while (!this.unread.isEmpty() && System.nanoTime() < deadlineNs) {
            this.read(this.unread.removeFirstLong());
        }

        // Only then can light_grid.slang tell what was there last frame.
        this.newHeldLight = this.heldLight != null && !heldLightBefore;
        this.replaced = false;
        if (this.building != null && this.building.isDone()) {
            this.replaced = this.grid != null;
            this.revision++;
            this.pending = this.building.join();
            this.building = null;
            this.grid = this.pending.grid();
        }
    }

    /** After writing uniforms for the new grid and before binding the scene that reads it. */
    public void record(SectionUpload upload, Vec3 camera) {
        if (this.pending != null) {
            SunflowerBuffer next = this.allocate((long) this.pending.wordCount() * Integer.BYTES);
            upload.copyTo(next).asIntBuffer().put(this.pending.words(), 0, this.pending.wordCount());
            this.pending = null;
            this.buffer.close();
            this.buffer = next;
            this.ctx.profiler.count("light grid uploads", 1);
            this.ctx.profiler.upload("light grid upload bytes", next.sizeBytes);
        }

        boolean drifted = Math.abs(camera.x - this.center.getX()) > MAX_DRIFT_BLOCKS
                || Math.abs(camera.y - this.center.getY()) > MAX_DRIFT_BLOCKS
                || Math.abs(camera.z - this.center.getZ()) > MAX_DRIFT_BLOCKS;
        if (this.building == null && (this.outdated || drifted || this.grid == null)) {
            this.startBuilding(camera);
        }
    }

    private @Nullable HeldLight findHeldLight(LocalPlayer player, float partialTicks, float turnDegrees) {
        InteractionHand hand = this.entityLights.brighterHand(player);
        EntityLights.Glow glow = player.isSpectator() ? null : this.entityLights.glowOf(player.getItemInHand(hand));
        if (glow == null) {
            return null;
        }

        boolean isOnTheRight = (hand == InteractionHand.MAIN_HAND) == (player.getMainArm() == HumanoidArm.RIGHT);
        Vec3 aside = Vec3.directionFromRotation(0, player.getViewYRot(partialTicks) + (isOnTheRight ? 90 : -90));
        Vec3 offset = player.getViewVector(partialTicks).scale(HELD_FORWARD).add(aside.scale(HELD_SIDEWAYS))
                .yRot((float) -Math.toRadians(turnDegrees)).add(HELD_OFFSET);
        Vec3 way = offset.normalize();
        Vec3 eye = player.getEyePosition(partialTicks);
        // Behind the surface of a wall or the floor it would light nothing of what is in view.
        HitResult wall = player.level().clip(new ClipContext(eye, eye.add(offset).add(way.scale(HELD_WALL_GAP)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        double reach = Math.max(wall.getLocation().distanceTo(eye) - HELD_WALL_GAP, 0);
        return new HeldLight(eye.add(way.scale(reach)), glow.radiance(), glow.range());
    }

    private void read(long node) {
        LightGridBuilder.Section section = this.findEmitters(node);
        LightGridBuilder.Section previous = section != null
                ? this.sections.put(node, section)
                : this.sections.remove(node);
        // Farther away it can wait until the grid moves there.
        this.outdated |= this.reaches(SectionPos.of(node).origin()) && !Objects.equals(section, previous);
    }

    private LightGridBuilder.@Nullable Section findEmitters(long node) {
        int y = SectionPos.y(node);
        ChunkAccess chunk = this.level.getChunk(SectionPos.x(node), SectionPos.z(node), ChunkStatus.FULL, false);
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
            if (emitter.buriable() && this.isBuried(section, origin, x, blockY, z)) {
                continue;
            }

            blocks.add(new BlockPos(x, blockY, z));
            emitters.add(emitter);
        }
        return blocks.isEmpty() ? null : new LightGridBuilder.Section(origin, blocks, emitters);
    }

    /** Whether nothing can see the block, like most of a lava lake. */
    private boolean isBuried(LevelChunkSection section, BlockPos origin, int x, int y, int z) {
        for (Direction side : Direction.values()) {
            int sideX = x + side.getStepX();
            int sideY = y + side.getStepY();
            int sideZ = z + side.getStepZ();
            boolean inside = ((sideX | sideY | sideZ) & ~SectionPos.SECTION_MASK) == 0;
            // Beyond the build limit the face is exposed, even though the level returns void air there.
            if (!inside && this.level.isOutsideBuildHeight(origin.getY() + sideY)) {
                return false;
            }
            BlockState neighbor = inside
                    ? section.getBlockState(sideX, sideY, sideZ)
                    : this.level.getBlockState(origin.offset(sideX, sideY, sideZ));
            // Void air is a chunk that isn't loaded yet. This section gets a new mesh, and so another look, when it is.
            if (!neighbor.isSolidRender() && !neighbor.is(Blocks.LAVA) && !neighbor.is(Blocks.VOID_AIR)) {
                return false;
            }
        }
        return true;
    }

    private void startBuilding(Vec3 camera) {
        this.center = BlockPos.containing(camera);
        this.outdated = false;
        int cellBlocks = LightGridBuilder.CELL_BLOCKS;
        this.nextOrigin = new BlockPos(
                Math.floorDiv(this.center.getX() - SIZE_X / 2 + cellBlocks / 2, cellBlocks) * cellBlocks,
                Math.floorDiv(this.center.getY() - SIZE_Y / 2 + cellBlocks / 2, cellBlocks) * cellBlocks,
                Math.floorDiv(this.center.getZ() - SIZE_Z / 2 + cellBlocks / 2, cellBlocks) * cellBlocks);

        List<LightGridBuilder.Section> nearby = new ArrayList<>();
        // A client's level itself always claims to have a chunk.
        this.sections.values().removeIf(section -> !this.level.getChunkSource().hasChunk(
                SectionPos.blockToSectionCoord(section.origin().getX()),
                SectionPos.blockToSectionCoord(section.origin().getZ())));
        for (LightGridBuilder.Section section : this.sections.values()) {
            if (this.reaches(section.origin())) {
                nearby.add(section);
            }
        }
        if (this.builder == null) {
            this.builder = new LightGridBuilder();
        }
        LightGridBuilder worker = this.builder;
        BlockPos origin = this.nextOrigin;
        LightGridBuilder.Grid previous = this.grid;
        this.building = CompletableFuture.supplyAsync(
                () -> worker.build(origin, nearby, previous), Util.backgroundExecutor());
    }

    /** Whether the grid that is there or being built has blocks of a section. */
    private boolean reaches(BlockPos sectionOrigin) {
        BlockPos offset = sectionOrigin.subtract(this.nextOrigin);
        return offset.getX() > -SectionPos.SECTION_SIZE && offset.getX() < SIZE_X
                && offset.getY() > -SectionPos.SECTION_SIZE && offset.getY() < SIZE_Y
                && offset.getZ() > -SectionPos.SECTION_SIZE && offset.getZ() < SIZE_Z;
    }

    private SunflowerBuffer allocate(long sizeBytes) {
        return SunflowerBuffer.deviceLocal(this.ctx, "light grid", sizeBytes,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
    }

    /**
     * Forgets all blocks. Sections that have changed but weren't read yet stay queued, as some may already be those of
     * the next world; a section that is gone simply has no blocks.
     */
    public void clear() {
        this.level = null;
        this.heldLight = null;
        this.sections.clear();
        // An abandoned worker can still be writing its arrays.
        this.builder = null;
        this.pending = null;
        this.building = null;
        this.grid = null;
        this.outdated = false;
    }

    @Override
    public void close() {
        this.clear();
        this.buffer.close();
    }
}
