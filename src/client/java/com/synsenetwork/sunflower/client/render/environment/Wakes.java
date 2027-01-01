package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.WakeFrame;
import com.synsenetwork.sunflower.client.data.WakeFrame.Stir;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.render.environment.WaterContacts.Movement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.List;

import static com.synsenetwork.sunflower.client.data.WakeFrame.BLOCKS;
import static com.synsenetwork.sunflower.client.data.WakeFrame.CELLS_PER_BLOCK;
import static com.synsenetwork.sunflower.client.data.WakeFrame.MAX_STIRS;
import static com.synsenetwork.sunflower.client.data.WakeFrame.STEP_SECONDS;

/**
 * The waves that boats, swimmers and everything else make as they move through water. The GPU lets them run over a
 * square around the camera in steps of the same length ({@code wake_step_pass.slang}), and draws their slopes into an
 * image ({@code wake_slope_pass.slang}) that {@code wakes.slang} looks up. There is one such square, so all of them run
 * over water of the same height: that which something near the camera last moved through. Render thread only.
 */
public final class Wakes implements AutoCloseable {
    /** Of the two pipelines that {@link #record} needs. */
    public static final String STEP_SHADER = "translucency/wake_step_pass";
    public static final String SLOPE_SHADER = "translucency/wake_slope_pass";
    /** Of the first of them: which of the frame's steps it is. */
    public static final int STEP_CONSTANT_BYTES = 4;

    /** {@code WAKE_CELLS} in {@code wakes.slang}. */
    private static final int CELLS = BLOCKS * CELLS_PER_BLOCK;
    /** Below 10 frames per second, the waves fall behind. */
    private static final int MAX_STEPS = 6;

    private static final double TICKS_PER_SECOND = 20;
    /** Water flows down from 8/9 of a block, and what floats in it doesn't tell the difference. */
    private static final float SAME_SURFACE = 0.3F;
    /** After so long without anything that moves, the water is calm. */
    private static final float CALM_SECONDS = 12;
    /** What moves through other water has to wait as long, so that two of them don't take turns. */
    private static final float SWITCH_SECONDS = 2;
    /** {@link #center} without any waves: no surface is that far down. */
    private static final double NOWHERE = -1e6;

    private final Gpu gpu;
    private final WaterContacts contacts = new WaterContacts();
    private final WaterMap water = new WaterMap();
    private final FrameBuffers buffers;
    /** The height of the water and how fast it rises, before and after a step. They swap roles. */
    private SunflowerImage state;
    private SunflowerImage nextState;
    private final SunflowerImage slopes;

    private double lastTicks = Double.NaN;
    /** What the steps are behind the world, always less than one. */
    private float secondsAhead;
    /** Of this frame, like the two after it. */
    private int steps;
    private List<Movement> movements = List.of();
    /** How many blocks {@link #corner} has moved, along x and z. */
    private BlockPos shift = BlockPos.ZERO;
    /** Since something has moved through the water at {@link #surface}. */
    private float calmSeconds = CALM_SECONDS;
    private float surface;
    /** The block at the lowest x and z of the square, in the layer of the surface. */
    private BlockPos corner = BlockPos.ZERO;

    public Wakes(Gpu gpu) {
        this.gpu = gpu;
        this.buffers = new FrameBuffers(gpu, "wakes", WakeFrame.SIZE_BYTES, BufferUse.UNIFORMS);
        this.state = this.image("wakes");
        this.nextState = this.image("next wakes");
        this.slopes = this.image("wake slopes");
    }

    private SunflowerImage image(String label) {
        return new SunflowerImage(this.gpu, label, PixelFormat.RGBA16F, CELLS, CELLS, ImageUse.OUTPUT);
    }

    public void write(DescriptorSets descriptors, int binding) {
        descriptors.image(binding, this.slopes.view);
    }

    /** Lets all water be calm, as after a change of world. */
    public void reset() {
        this.contacts.clear();
        this.lastTicks = Double.NaN;
        this.secondsAhead = 0;
        this.calmSeconds = CALM_SECONDS;
    }

    /** Before {@link #center} and {@link #record} of the same frame. */
    public void beginFrame(LevelRenderState state) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (!config.waterWaves || !config.waterWakes) {
            this.reset();
            return;
        }

        double ticks = state.gameTime + (double) state.worldPartialTicks;
        // A server may correct the time either way, and it isn't known yet in the first frame.
        double ticksPassed = Double.isNaN(this.lastTicks) ? 0 : Math.max(ticks - this.lastTicks, 0);
        this.lastTicks = ticks;
        float seconds = (float) Math.min(ticksPassed / TICKS_PER_SECOND + this.secondsAhead, MAX_STEPS * STEP_SECONDS);
        this.steps = (int) (seconds / STEP_SECONDS);
        this.secondsAhead = seconds - this.steps * STEP_SECONDS;
        if (this.steps > 0) {
            this.follow(Minecraft.getInstance().level, state.cameraRenderState.pos, state.worldPartialTicks);
        }
        if (this.hasWaves()) {
            Vec3 corner = Vec3.atLowerCornerOf(this.corner);
            List<Stir> stirs = this.movements.stream().map(movement -> movement.stir().relativeTo(corner)).toList();
            this.buffers.write(new WakeFrame(this.shift.getX(), this.shift.getZ(), this.steps, this.secondsAhead,
                    stirs, this.water.rows()));
        }
    }

    /** Finds out what moves through the water, and moves the square along with the camera. */
    private void follow(ClientLevel level, Vec3 camera, float partialTicks) {
        boolean wasCalm = !this.hasWaves();
        this.calmSeconds += this.steps * STEP_SECONDS;

        List<Movement> all = this.contacts.follow(level, camera, partialTicks);
        boolean switches = !all.isEmpty() && this.calmSeconds > SWITCH_SECONDS && all.stream().noneMatch(this::isHere);
        if (switches) {
            this.surface = all.getFirst().surface();
        }
        this.movements = all.stream().filter(this::isHere).limit(MAX_STIRS).toList();
        if (!this.movements.isEmpty()) {
            this.calmSeconds = 0;
        }
        if (!this.hasWaves()) {
            return;
        }

        BlockPos lastCorner = this.corner;
        this.corner = BlockPos.containing(camera.x, this.surface, camera.z)
                .offset(-BLOCKS / 2, 0, -BLOCKS / 2);
        if (wasCalm || switches) {
            this.water.fill(level, this.corner);
            // Nothing is left of a square that has moved by its own width.
            this.shift = new BlockPos(BLOCKS, 0, 0);
        } else {
            this.water.move(level, lastCorner, this.corner);
            this.shift = this.corner.subtract(lastCorner);
        }
    }

    private boolean isHere(Movement movement) {
        return Math.abs(movement.surface() - this.surface) < SAME_SURFACE;
    }

    private boolean hasWaves() {
        return this.calmSeconds < CALM_SECONDS;
    }

    /** {@code Frame.wakeCenter}: the middle of the square on the surface, as seen from the camera. */
    public Vec3 center(Vec3 camera) {
        if (!this.hasWaves()) {
            return new Vec3(0, NOWHERE, 0);
        }

        double half = BLOCKS / 2.0;
        return new Vec3(this.corner.getX() + half, this.surface, this.corner.getZ() + half).subtract(camera);
    }

    /**
     * {@code Barriers.sceneToTracing} orders it before its use.
     *
     * @param step  runs {@link #STEP_SHADER}
     * @param slope runs {@link #SLOPE_SHADER}
     */
    public void record(GpuCommands commands, ComputePipeline step, ComputePipeline slope) {
        if (!this.hasWaves()) {
            return;
        }

        for (int i = 0; i < this.steps; i++) {
            step.descriptors.buffer(0, this.buffers.get());
            step.descriptors.image(1, this.state);
            step.descriptors.image(2, this.nextState);
            int stepIndex = i;
            step.dispatch(commands, CELLS, CELLS, out -> out.put(stepIndex));
            commands.barriers.computeToCompute();

            SunflowerImage last = this.state;
            this.state = this.nextState;
            this.nextState = last;
        }

        slope.descriptors.buffer(0, this.buffers.get());
        slope.descriptors.image(1, this.state);
        slope.descriptors.image(2, this.slopes);
        slope.dispatch(commands, CELLS, CELLS);
        commands.mark(Section.GEOMETRY, "wakes");
    }

    @Override
    public void close() {
        this.state.close();
        this.nextState.close();
        this.slopes.close();
        this.buffers.close();
    }
}
