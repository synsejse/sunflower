package com.synsenetwork.sunflower.client.render.environment;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Follows which entities near the camera push the surface of water aside, for {@link Wakes}. Render thread only. */
final class WaterContacts {
    /**
     * What has moved within the surface of water, from where to where. Depths are those of the hollow that it pushes
     * into the water, in blocks and 0 without contact.
     *
     * @param surface the height of the water
     * @param radius  of the hollow
     */
    record Stir(Vec3 before, Vec3 now, float depthBefore, float depthNow, float surface, float radius) {
    }

    /** @param surface that of the water around it, or above it, {@code NaN} without any */
    private record Contact(Vec3 position, float surface, float depth) {
    }

    private static final double MAX_DISTANCE = 32;
    /** Smaller ones would fall between the cells of {@link Wakes}. They push as much water aside, but less deep. */
    private static final float MIN_RADIUS = 0.25F;
    /** What moves less than that rests, in blocks. */
    private static final double MIN_MOVEMENT = 1e-3;

    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
    private Map<Entity, Contact> contacts = new IdentityHashMap<>();

    /** Forgets everything, so that nothing counts as moved the next time. */
    void clear() {
        this.contacts.clear();
    }

    /** What has moved within water since the last call, closest to the camera first. */
    List<Stir> follow(ClientLevel level, Vec3 camera, float partialTicks) {
        Map<Entity, Contact> before = this.contacts;
        this.contacts = new IdentityHashMap<>();
        List<Stir> stirs = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            // Whoever rides a boat sits lower than the water around it.
            if (entity.isSpectator() || entity.isPassenger()
                    || entity.distanceToSqr(camera) > MAX_DISTANCE * MAX_DISTANCE) {
                continue;
            }

            Contact now = this.contactOf(level, entity, entity.getPosition(partialTicks));
            this.contacts.put(entity, now);
            Contact last = before.get(entity);
            if (last != null && this.hasMoved(last, now)) {
                stirs.add(this.stir(entity, last, now));
            }
        }

        stirs.sort(Comparator.comparingDouble(stir -> stir.now.distanceToSqr(camera)));
        return stirs;
    }

    private Contact contactOf(ClientLevel level, Entity entity, Vec3 position) {
        float width = entity.getBbWidth();
        double top = position.y + entity.getBbHeight();
        float surface = this.surfaceOver(level, position, top + width);
        // Displays and markers have no size.
        if (Float.isNaN(surface) || width == 0) {
            return new Contact(position, surface, 0);
        }

        // Water flows in below what is deeper than half its width, and closes over what dives.
        double depth = Math.min(Math.min(surface, top) - position.y, width / 2);
        double shown = 1 - Math.max(surface - top, 0) / width;
        float spread = Mth.square(Math.min(width / 2 / MIN_RADIUS, 1));
        return new Contact(position, surface, (float) Math.max(depth * shown * spread, 0));
    }

    /** The height of the water that begins at a position. {@code NaN} without any, or if it goes on above the top. */
    private float surfaceOver(ClientLevel level, Vec3 position, double top) {
        float surface = Float.NaN;
        this.block.set(position.x, position.y, position.z);
        for (int y = this.block.getY(); y <= Mth.floor(top); y++) {
            FluidState fluid = level.getFluidState(this.block.setY(y));
            if (!fluid.is(FluidTags.WATER)) {
                return surface;
            }
            surface = y + fluid.getHeight(level, this.block);
        }
        return surface <= top ? surface : Float.NaN;
    }

    private boolean hasMoved(Contact before, Contact now) {
        if (before.depth == 0 && now.depth == 0) {
            return false;
        }
        return Math.abs(now.depth - before.depth) > MIN_MOVEMENT
                || now.position.subtract(before.position).horizontalDistance() > MIN_MOVEMENT;
    }

    private Stir stir(Entity entity, Contact before, Contact now) {
        float radius = Math.max(entity.getBbWidth() / 2, MIN_RADIUS);
        // Whoever leaves the water has left it where it was.
        float surface = now.depth > 0 ? now.surface : before.surface;
        return new Stir(before.position, now.position, before.depth, now.depth, surface, radius);
    }
}
