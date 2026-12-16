package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.render.frame.CameraView;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Finds out whether the camera stands under a canopy or a roof with gaps, where lightshafts are worth showing strongly.
 * Complementary's scene-aware lightshafts look that up in the middle of their shadow map. Here the world's heightmap
 * says what that would hold.
 */
final class LightshaftSense {
    private static final int GRID = 5;
    /** How much taller than the camera its surroundings have to be on average, in blocks. */
    private static final float TALL_BLOCKS = 6;
    private static final float MAX_HEIGHT_BLOCKS = 15;
    private static final int SEARCH_ABOVE = 48;
    private static final int SEARCH_BELOW = 64;
    private static final int SKY_SEARCH_BLOCKS = 128;

    /** The shadow map covers this many blocks to each side, and this share of it shows the middle at full size. */
    private static final float SHADOW_DISTANCE = 192;
    private static final float SHADOW_UNDISTORTED = 25.6F / SHADOW_DISTANCE;

    private static final float STEP = 1 / 255.0F;
    private static final float STEP_SECONDS = 1 / 15.0F;

    private float strength;
    private float pendingSeconds;

    /**
     * Returns how strong the Overworld's lightshafts should be, from 0 to 1.
     *
     * @param seconds since the last update, infinite to arrive at once
     */
    float followCanopy(Level level, CameraView view, Vector3fc light, float seconds) {
        if (!this.isDue(seconds)) {
            return this.strength;
        }

        boolean open = this.seesMuchSky(level, view);
        boolean rises = !open && this.heightOfSurroundings(level, view.camera(), light) > TALL_BLOCKS;
        return this.step(rises, open ? 3 : 2, seconds);
    }

    /** The same for how much of its color the End's beams lose while the dragon fights. */
    float followDragonFight(boolean fighting, float seconds) {
        return this.isDue(seconds) ? this.step(fighting, 2, seconds) : this.strength;
    }

    private boolean isDue(float seconds) {
        this.pendingSeconds += seconds;
        return this.pendingSeconds >= STEP_SECONDS;
    }

    private float step(boolean rises, int fallSteps, float seconds) {
        this.pendingSeconds = 0;
        if (Float.isInfinite(seconds)) {
            this.strength = rises ? 1 : 0;
        } else {
            this.strength = Math.clamp(this.strength + (rises ? STEP : -STEP * fallSteps), 0, 1);
        }
        return this.strength;
    }

    /** Looks along the light at what is nearest to it, at points as far around the camera as Complementary's. */
    private float heightOfSurroundings(Level level, Vec3 camera, Vector3fc light) {
        Vector3f right = new Vector3f(0, 0, 1).cross(light).normalize();
        Vector3f up = light.cross(right, new Vector3f());
        float sum = 0;
        for (int i = 0; i < GRID; i++) {
            for (int j = 0; j < GRID; j++) {
                float x = 0.8F * (i + 0.25F) / GRID - 0.4F;
                float y = 0.8F * (j + 0.45F) / GRID - 0.4F;
                float scale = SHADOW_DISTANCE * SHADOW_UNDISTORTED
                        / (1 - (1 - SHADOW_UNDISTORTED) * (float) Math.sqrt(x * x + y * y));
                Vec3 point = camera.add(
                        (right.x * x + up.x * y) * scale, (right.y * x + up.y * y) * scale,
                        (right.z * x + up.z * y) * scale);
                sum += this.casterHeight(level, camera, point, light);
            }
        }
        return sum / (GRID * GRID);
    }

    /** How far above the camera the light through a point meets the world. */
    private float casterHeight(Level level, Vec3 camera, Vec3 point, Vector3fc light) {
        for (int distance = SEARCH_ABOVE; distance > -SEARCH_BELOW; distance--) {
            double y = point.y + light.y() * distance;
            if (y < this.surfaceHeight(level, point.x + light.x() * distance, point.z + light.z() * distance)) {
                return Math.clamp((float) (y - camera.y), 0, MAX_HEIGHT_BLOCKS);
            }
        }
        return 0;
    }

    /** Whether most of the upper edge of the screen shows sky. */
    private boolean seesMuchSky(Level level, CameraView view) {
        int open = 0;
        for (int i = 0; i < GRID; i++) {
            Vector4f point = view.clipToWorld().transform(new Vector4f(0.4F * i - 0.8F, 0.8F, 0, 1));
            Vector3f direction = new Vector3f(point.x, point.y, point.z).sub(view.eye().mul(point.w, new Vector3f()))
                    .normalize();
            open += this.reachesSky(level, view.camera(), direction) ? 1 : 0;
        }
        return open > GRID / 2;
    }

    private boolean reachesSky(Level level, Vec3 camera, Vector3fc direction) {
        for (int distance = 1; distance < SKY_SEARCH_BLOCKS; distance++) {
            if (camera.y + direction.y() * distance < this.surfaceHeight(
                    level, camera.x + direction.x() * distance, camera.z + direction.z() * distance)) {
                return false;
            }
        }
        return direction.y() > 0;
    }

    private int surfaceHeight(Level level, double x, double z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z));
    }
}
