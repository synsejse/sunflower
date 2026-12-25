package com.synsenetwork.sunflower.client.render.photo;

import net.minecraft.client.Camera;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.EnumSet;
import java.util.Set;

/** The camera of the photo mode. It flies through everything, and neither the world nor the player know of it. */
public final class PhotoCamera {
    /** What a held key does. */
    enum Move {
        FORWARD(0, 0, 1), BACK(0, 0, -1), LEFT(-1, 0, 0), RIGHT(1, 0, 0), UP(0, 1, 0), DOWN(0, -1, 0),
        ROLL_LEFT(0, 0, 0), ROLL_RIGHT(0, 0, 0), FAST(0, 0, 0);

        /** Right, up in the world, and ahead. */
        private final Vector3fc direction;

        Move(float right, float up, float ahead) {
            this.direction = new Vector3f(right, up, ahead);
        }
    }

    private static final float BLOCKS_PER_SECOND = 5;
    private static final float FAST_FACTOR = 5;
    private static final float ROLL_DEGREES_PER_SECOND = 30;
    /** How long it takes to get about two thirds up to speed, or to stop. */
    private static final float INERTIA_SECONDS = 0.08F;
    /** Slower than this, in blocks per second, it stands still. */
    private static final float MIN_SPEED = 0.02F;
    private static final float MAX_FRAME_SECONDS = 0.1F;
    private static final float MAX_PITCH = 90;
    private static final float HALF_TURN = 180;

    private final PhotoSettings settings;
    private final double maxDistance;
    private final Set<Move> held = EnumSet.noneOf(Move.class);
    private final Vector3f velocity = new Vector3f();
    /** Where the player is, which the world is loaded around. On a server they may be on their way. */
    private Vec3 middle;
    private Vec3 position;
    private float yaw;
    private float pitch;
    private long lastFrameNs = System.nanoTime();

    /** @param maxDistance how many blocks it may get away from the player */
    PhotoCamera(Camera camera, PhotoSettings settings, double maxDistance) {
        this.settings = settings;
        this.maxDistance = maxDistance;
        this.middle = camera.position();
        this.position = this.middle;
        this.yaw = camera.yRot();
        this.pitch = camera.xRot();
    }

    void hold(Move move, boolean isHeld) {
        if (isHeld) {
            this.held.add(move);
        } else {
            this.held.remove(move);
        }
    }

    void turn(float yawDegrees, float pitchDegrees) {
        this.yaw += yawDegrees;
        this.pitch = Mth.clamp(this.pitch + pitchDegrees, -MAX_PITCH, MAX_PITCH);
    }

    /**
     * Moves on by the time since the last frame, as the world's own time stands still.
     *
     * @param middle where the player is
     */
    void beginFrame(Vec3 middle) {
        this.middle = middle;
        long now = System.nanoTime();
        float seconds = Math.min((now - this.lastFrameNs) * 1e-9F, MAX_FRAME_SECONDS);
        this.lastFrameNs = now;

        if (this.held.contains(Move.ROLL_LEFT) != this.held.contains(Move.ROLL_RIGHT)) {
            float turn = this.held.contains(Move.ROLL_LEFT) ? -ROLL_DEGREES_PER_SECOND : ROLL_DEGREES_PER_SECOND;
            this.settings.roll = Mth.clamp(this.settings.roll + turn * seconds, -HALF_TURN, HALF_TURN);
        }

        Vector3f wanted = this.heldVelocity();
        this.velocity.lerp(wanted, 1 - (float) Math.exp(-seconds / INERTIA_SECONDS));
        if (wanted.lengthSquared() == 0 && this.velocity.lengthSquared() < MIN_SPEED * MIN_SPEED) {
            this.velocity.zero();
        }
        this.moveTo(this.position.add(new Vec3(this.velocity).scale(seconds)));
    }

    /** In blocks per second. */
    private Vector3f heldVelocity() {
        Vector3f direction = new Vector3f();
        this.held.forEach(move -> direction.add(move.direction));

        Vector3f ahead = Vec3.directionFromRotation(this.pitch, this.yaw).toVector3f();
        Vector3f right = Vec3.directionFromRotation(0, this.yaw + 90).toVector3f();
        Vector3f velocity = ahead.mul(direction.z).add(right.mul(direction.x)).add(0, direction.y, 0);
        if (velocity.lengthSquared() == 0) {
            return velocity;
        }
        return velocity.normalize(BLOCKS_PER_SECOND * (this.held.contains(Move.FAST) ? FAST_FACTOR : 1));
    }

    /** As far as the world is loaded. */
    void moveTo(Vec3 position) {
        Vec3 offset = position.subtract(this.middle);
        double distance = offset.length();
        this.position = distance > this.maxDistance
                ? this.middle.add(offset.scale(this.maxDistance / distance)) : position;
    }

    public Vec3 position() {
        return this.position;
    }

    public float yaw() {
        return this.yaw;
    }

    public float pitch() {
        return this.pitch;
    }

    /** In degrees, clockwise. */
    public float roll() {
        return this.settings.roll;
    }
}
