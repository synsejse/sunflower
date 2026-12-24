package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.mixin.client.multiplayer.ClientLevelAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * The flash of the last bolt of lightning, which lights up the clouds around it and, for a moment, outshines the sun or
 * the moon. Render thread only.
 */
final class Lightning {
    /**
     * How far up a bolt its light comes from, or above the camera if that is higher up than the strike, for which
     * the light would come from below otherwise. Vanilla's bolts are twice as tall.
     */
    private static final double LIGHT_HEIGHT = 64;
    /** Vanilla's flash ends within a tick. This one goes out like a lamp, so that the last of it doesn't flicker. */
    private static final float RISE_SECONDS = 0.01F;
    private static final float FADE_SECONDS = 0.07F;
    /** The land gets half the light from a bolt this far away. */
    private static final double HALF_LIGHT_DISTANCE = 128;
    /** What is left of a flash when the sun or the moon takes over again. It is about as bright as they are in rain. */
    private static final float MIN_LIGHT = 0.03F;

    private final SmoothedValue flash = new SmoothedValue(RISE_SECONDS, FADE_SECONDS);
    private Vec3 source = Vec3.ZERO;
    private Vector3f offset = new Vector3f();
    private float change;

    /** @param seconds since the last frame, infinite to forget the last flash */
    void beginFrame(ClientLevel level, Vec3 camera, float seconds) {
        boolean flashes = ((ClientLevelAccessor) level).sunflower$skyFlashTime() > 0
                && !Minecraft.getInstance().options.hideLightningFlash().get()
                && SunflowerConfig.HANDLER.instance().thunderstorms;
        if (flashes) {
            this.findBolt(level, camera);
        }

        float last = this.flash.value();
        this.change = Math.abs(this.flash.follow(flashes ? 1 : 0, seconds) - last);
        this.offset = this.source.subtract(camera).toVector3f();
    }

    private void findBolt(ClientLevel level, Vec3 camera) {
        double closest = Double.POSITIVE_INFINITY;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LightningBolt) || entity.distanceToSqr(camera) >= closest) {
                continue;
            }

            closest = entity.distanceToSqr(camera);
            this.source = new Vec3(entity.getX(), Math.max(entity.getY(), camera.y) + LIGHT_HEIGHT, entity.getZ());
        }
    }

    /** {@code frame.lightningOffset}, from the camera to where the light comes from. */
    Vector3f offset() {
        return this.offset;
    }

    /** {@code frame.lightningFlash}, from 0 to 1 */
    float flash() {
        return this.flash.value();
    }

    /** {@code frame.lightningLight}, how much of it reaches the land. 0 once sun or moon light it again. */
    float light() {
        double distance = Math.hypot(this.offset.x, this.offset.z) / HALF_LIGHT_DISTANCE;
        float light = this.flash.value() / (float) (1 + distance * distance);
        return light < MIN_LIGHT ? 0 : light;
    }

    /** How much {@link #flash} has changed since the last frame. */
    float change() {
        return this.change;
    }
}
