package com.synsenetwork.sunflower.client.render.photo;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.environment.Atmosphere;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.render.photo.LongExposure.Scene;
import com.synsenetwork.sunflower.client.render.post.PictureLook;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Takes the place of vanilla's screenshots: time stops, the camera leaves the player, and the picture gets better the
 * longer it stays the same, see {@link LongExposure}. {@link PhotoModeScreen} has the controls, and closing it ends the
 * photo mode. Render thread only.
 */
public final class PhotoMode implements AutoCloseable {
    /** What something the camera focuses on can be away at most, in blocks. Farther away, nothing gets sharper. */
    static final float MAX_FOCUS_DISTANCE = 256;
    static final float MIN_FOCUS_DISTANCE = 0.25F;

    /** Of the render distance around the player, which is all that the client knows of the world. */
    private static final double REACH = 0.5;
    private static final int BLOCKS_PER_CHUNK = 16;
    /** How far the player's model sticks out of their hitbox, in blocks. */
    private static final double ARM_THICKNESS = 0.25;

    private final LongExposure exposure;
    private final Atmosphere atmosphere;
    /** All {@code null} while the photo mode is closed. */
    private @Nullable PhotoCamera camera;
    private @Nullable PhotoWorld world;
    private @Nullable PhotoSettings settings;
    /** Whether the HUD has to come back afterwards. */
    private boolean hidHud;
    private long openedMs;
    /** Who hears of the photo that the next frame saves, if any. */
    private @Nullable Consumer<Component> photoRequest;

    /** @throws RuntimeException if the shader fails to load */
    public PhotoMode(Gpu gpu, SceneBindings scene, Atmosphere atmosphere) {
        this.exposure = new LongExposure(gpu, scene);
        this.atmosphere = atmosphere;
    }

    public boolean isOpen() {
        return this.camera != null;
    }

    /**
     * Opens the photo mode, or takes a photo in it.
     *
     * @return whether vanilla must not save a screenshot. It still does in menus and with Ctrl held.
     */
    public boolean takeScreenshotKey(Minecraft minecraft, boolean controlDown) {
        if (this.isOpen()) {
            return minecraft.gui.screen() instanceof PhotoModeScreen screen && screen.takePhoto();
        }
        if (controlDown || !SunflowerConfig.HANDLER.instance().photoMode || minecraft.gui.screen() != null) {
            return false;
        }

        this.open(minecraft);
        return true;
    }

    public void open(Minecraft minecraft) {
        minecraft.gui.setScreen(new PhotoModeScreen(this));
    }

    /** Only for the screen, when it comes. It may do so again after a dialog of a server has covered it. */
    void enter(Minecraft minecraft) {
        Camera start = minecraft.gameRenderer.mainCamera();
        double reach = minecraft.options.getEffectiveRenderDistance() * BLOCKS_PER_CHUNK * REACH;
        this.world = new PhotoWorld(minecraft.level, this.atmosphere);
        this.settings = new PhotoSettings(SunflowerConfig.HANDLER.instance(), start.getFov(), this.world.own());
        this.camera = new PhotoCamera(start, this.settings, reach);
        this.openedMs = Util.getMillis();

        this.hidHud = !minecraft.gui.hud.isHidden();
        if (this.hidHud) {
            minecraft.gui.hud.toggle();
        }
    }

    /** Only for the screen, when it goes. */
    void leave(Minecraft minecraft) {
        if (!this.isOpen()) {
            return;
        }

        this.world.restore(minecraft.gameRenderer.mainCamera());
        this.camera = null;
        this.world = null;
        this.settings = null;
        this.photoRequest = null;
        this.exposure.release();
        if (this.hidHud && minecraft.gui.hud.isHidden()) {
            minecraft.gui.hud.toggle();
        }
    }

    /** Starts over with everything but the place. */
    void resetSettings(Minecraft minecraft) {
        this.settings.reset(SunflowerConfig.HANDLER.instance(), minecraft.options.fov().get(), this.world.own());
    }

    /** Only while the photo mode is open. */
    public PhotoSettings settings() {
        return this.settings;
    }

    /** Only while the photo mode is open. */
    public PhotoCamera camera() {
        return this.camera;
    }

    public LongExposure exposure() {
        return this.exposure;
    }

    /** Whether the time and the weather can be others than the world's. */
    boolean canChangeSky(Minecraft minecraft) {
        return this.isWorldFrozen(minecraft) && this.world.hasSky();
    }

    /** Where the camera is in this frame, once for each. Only while the photo mode is open. */
    public PhotoCamera moveCamera() {
        Minecraft minecraft = Minecraft.getInstance();
        // The game takes a player who only looks for one who has left, and slows down.
        minecraft.getFramerateLimitTracker().onInputReceived();
        this.camera.beginFrame(minecraft.player.getEyePosition());
        if (this.isWorldFrozen(minecraft)) {
            this.world.show(this.settings.sky, minecraft.gameRenderer.mainCamera(), this.camera.position());
        }
        return this.camera;
    }

    /** Not while the camera is still inside of the player, who then only casts a shadow, as in the game. */
    public boolean seesPlayer() {
        AABB body = Minecraft.getInstance().player.getBoundingBox().inflate(ARM_THICKNESS);
        return this.settings.player.isShown() && !body.contains(this.camera.position());
    }

    /** Who is left out of the photo, shadow and all. {@code null} for no one. */
    public @Nullable Entity hiddenPlayer() {
        return this.isOpen() && !this.settings.player.isShown() ? Minecraft.getInstance().player : null;
    }

    /** See {@link PhotoPlayer#turnDegrees}. */
    public float playerTurnDegrees() {
        return this.isOpen() ? this.settings.player.turnDegrees() : 0;
    }

    /** Changes how the player is drawn. Leaves everyone else alone. */
    public void pose(Avatar avatar, AvatarRenderState state) {
        if (this.isOpen() && avatar == Minecraft.getInstance().player) {
            this.settings.player.apply(state, this.camera.position());
        }
    }

    /** Makes vanilla draw as from a camera that is no one's eyes. */
    public void freeFromPlayer(CameraRenderState state) {
        state.isFirstPerson = false;
        state.entityRenderState.isLiving = false;
        state.entityRenderState.isPlayer = false;
        state.entityRenderState.isSleeping = false;

        // Seen from inside a block, everything is hidden behind it.
        Minecraft minecraft = Minecraft.getInstance();
        state.smartCull &= !minecraft.level.getBlockState(state.blockPos).isSolidRender();
    }

    /** Whether frames show the same world. On a server and in a world that is open to others, time goes on. */
    public boolean isWorldFrozen(Minecraft minecraft) {
        return this.isOpen() && minecraft.isPaused();
    }

    /** {@link Util#getMillis}, except that it stands still in the photo mode. */
    public long timeMs() {
        return this.isOpen() ? this.openedMs : Util.getMillis();
    }

    public PictureLook look(SunflowerConfig config) {
        return this.isOpen() ? this.settings.look() : PictureLook.of(config);
    }

    /**
     * Decides what a frame adds to the {@link #exposure}.
     *
     * @param view          where it is seen from, without a lens
     * @param sceneRevision {@link Scene#sceneRevision}
     */
    public void beginFrame(CameraView view, PictureSettings picture, long sceneRevision) {
        if (!this.isOpen()) {
            return;
        }

        boolean canStay = this.isWorldFrozen(Minecraft.getInstance()) && picture.isFinished();
        Scene scene = canStay
                ? new Scene(view, picture, sceneRevision, this.settings.player, this.settings.sky,
                        this.settings.photoScale)
                : null;
        this.exposure.beginFrame(scene, this.settings.lens(), this.photoRequest != null);
    }

    /** What the frame adds to the {@link #exposure}, {@code null} for one as in the game. */
    public @Nullable PhotoSample sample() {
        return this.isOpen() ? this.exposure.sample() : null;
    }

    /** From where the frame is traced instead of {@code view}. */
    public CameraView throughLens(CameraView view) {
        PhotoSample sample = this.sample();
        return sample != null ? this.settings.lens().through(sample.lensPoint(), view) : view;
    }

    /** @param whenSaved hears from any thread what has become of the photo */
    public void requestPhoto(Consumer<Component> whenSaved) {
        this.photoRequest = whenSaved;
    }

    /** The request that this frame has to meet, {@code null} if there is none. */
    public @Nullable Consumer<Component> takePhotoRequest() {
        Consumer<Component> request = this.photoRequest;
        this.photoRequest = null;
        return request;
    }

    /**
     * Focuses on what is at a place in the picture.
     *
     * @param x from -1 on the left to 1 on the right
     * @param y from -1 at the bottom to 1 at the top
     */
    void focusOn(Minecraft minecraft, double x, double y) {
        Camera camera = minecraft.gameRenderer.mainCamera();
        double halfHeight = Math.tan(Math.toRadians(this.settings.fieldOfView) / 2);
        double halfWidth = halfHeight * minecraft.getWindow().getWidth() / minecraft.getWindow().getHeight();
        Vec3 ahead = new Vec3(camera.forwardVector());
        Vec3 reach = ahead
                .subtract(new Vec3(camera.leftVector()).scale(x * halfWidth))
                .add(new Vec3(camera.upVector()).scale(y * halfHeight))
                .scale(MAX_FOCUS_DISTANCE);

        Vec3 from = camera.position();
        Vec3 to = from.add(reach);
        HitResult block = minecraft.level.clip(new ClipContext(
                from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, minecraft.player));
        Vec3 nearest = block.getLocation();
        for (Entity entity : minecraft.level.getEntities((Entity) null, new AABB(from, nearest),
                other -> !other.isSpectator() && other != this.hiddenPlayer())) {
            nearest = entity.getBoundingBox().clip(from, nearest).orElse(nearest);
        }
        this.settings.focusDistance = Math.clamp(
                (float) nearest.subtract(from).dot(ahead), MIN_FOCUS_DISTANCE, MAX_FOCUS_DISTANCE);
    }

    @Override
    public void close() {
        this.exposure.close();
    }
}
