package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Follows where players, mobs and vehicles near the camera have gone in the last moment, so that {@link WavingFoliage}
 * can bend the plants there aside. Render thread only.
 */
final class Footprints {
    /**
     * A straight part of someone's way, {@code Stretch} in {@code bending.slang}. Ages are 0 where someone is now and
     * 1 where plants have straightened up again.
     *
     * @param from   between the feet, like {@code to}
     * @param radius of whoever went there
     */
    record Stretch(Vec3 from, Vec3 to, float fromAge, float toAge, float radius, float height) {
        static final int SIZE_BYTES = 48;
        /** {@code REACH} in {@code bending.slang}, and a block for what grows out of its own. */
        private static final double REACH_BLOCKS = 1.6;

        /** Whether plants in the section with this corner may lean away from it. */
        boolean reaches(BlockPos section) {
            double reach = this.radius + REACH_BLOCKS;
            return this.overlaps(this.from.x, this.to.x, reach, section.getX())
                    && this.overlaps(this.from.y, this.to.y, reach + this.height, section.getY())
                    && this.overlaps(this.from.z, this.to.z, reach, section.getZ());
        }

        private boolean overlaps(double from, double to, double reach, int corner) {
            return Math.max(from, to) + reach > corner
                    && Math.min(from, to) - reach < corner + SectionPos.SECTION_SIZE;
        }

        /** Relative to the corner of a section. */
        void write(Std140Writer out, BlockPos section) {
            Vec3 corner = Vec3.atLowerCornerOf(section);
            out.put(this.from.subtract(corner)).put(this.fromAge).put(this.to.subtract(corner)).put(this.toAge)
                    .put(this.radius).put(this.height).alignToStruct();
        }
    }

    private record Step(Vec3 position, double ticks) {
    }

    private static final double MAX_DISTANCE = 32;
    /** How long plants take to straighten up. */
    private static final double RECOVERY_TICKS = 16;
    private static final double TICKS_PER_STEP = 2;
    /** Whoever is farther away than that after one step hasn't walked there. */
    private static final double MAX_STEP_BLOCKS = 8;
    private static final double SAME_PLACE_BLOCKS = 0.05;

    /** The last steps of everyone, oldest first. */
    private Map<Entity, List<Step>> steps = new IdentityHashMap<>();

    void clear() {
        this.steps.clear();
    }

    /** @param ticks the time in the world */
    List<Stretch> follow(ClientLevel level, Vec3 camera, double ticks, float partialTicks) {
        Map<Entity, List<Step>> before = this.steps;
        this.steps = new IdentityHashMap<>();
        List<Stretch> stretches = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            boolean treads = entity instanceof LivingEntity || entity instanceof VehicleEntity;
            // Bent grass would give away who is invisible, and the stands that maps hide under their decorations.
            if (!treads || entity.isInvisible() || entity.isSpectator() || entity.isPassenger()
                    || entity.distanceToSqr(camera) > MAX_DISTANCE * MAX_DISTANCE) {
                continue;
            }

            Step now = new Step(entity.getPosition(partialTicks), ticks);
            List<Step> way = before.getOrDefault(entity, new ArrayList<>());
            this.extend(way, now);
            this.steps.put(entity, way);

            for (int i = 0; i < way.size(); i++) {
                Step from = way.get(i);
                Step to = i + 1 < way.size() ? way.get(i + 1) : now;
                stretches.add(new Stretch(from.position, to.position, this.age(from, now), this.age(to, now),
                        entity.getBbWidth() / 2, entity.getBbHeight()));
            }
        }
        return stretches;
    }

    /** Adds a step where someone has moved on, and drops those that no longer show. */
    private void extend(List<Step> way, Step now) {
        if (!way.isEmpty() && !way.getLast().position.closerThan(now.position, MAX_STEP_BLOCKS)) {
            way.clear();
        }

        if (way.isEmpty()) {
            way.add(now);
        } else if (way.getLast().position.closerThan(now.position, SAME_PLACE_BLOCKS)) {
            // Plants only begin to straighten up once whoever stands there goes on.
            way.set(way.size() - 1, new Step(way.getLast().position, now.ticks));
        } else if (now.ticks - way.getLast().ticks >= TICKS_PER_STEP) {
            way.add(now);
        }

        while (way.size() > 1 && this.age(way.get(1), now) >= 1) {
            way.removeFirst();
        }
    }

    private float age(Step step, Step now) {
        return (float) Math.clamp((now.ticks - step.ticks) / RECOVERY_TICKS, 0, 1);
    }
}
