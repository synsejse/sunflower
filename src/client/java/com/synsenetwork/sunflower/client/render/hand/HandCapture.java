package com.synsenetwork.sunflower.client.render.hand;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import com.synsenetwork.sunflower.client.scene.dynamic.HandPlacement;
import com.synsenetwork.sunflower.client.scene.dynamic.HandSubmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/** Has vanilla submit the player's hands to the dynamic scene, where rays from {@link HandLayerPass} find them. */
public final class HandCapture {
    /**
     * The hands are traced this much smaller and closer to the eye, which looks the same. As they are then within the
     * 0.3 blocks that the player keeps from walls, they neither vanish into those nor get dark there.
     */
    private static final float SCALE = 0.3f;
    /** Vanilla's, for the hands. */
    private static final float NEAR_PLANE = 0.05f;

    private final DynamicScene scene;
    private boolean isActive;
    private @Nullable HandArea area;

    public HandCapture(DynamicScene scene) {
        this.scene = scene;
    }

    /** Whether this frame's hands are ours to draw, and not vanilla's. */
    public boolean isActive() {
        return this.isActive;
    }

    /** Where this frame's hands are on the display, {@code null} if there are none to draw. */
    public @Nullable HandArea area() {
        return this.area;
    }

    /**
     * Adds them where {@code view} shows them as vanilla's own projection would.
     *
     * @param showsBuffer whether the frame shows a debug view, which has no exposure to show hands in. Vanilla draws
     *                    its own on that.
     */
    public void beginFrame(CameraView view, CameraRenderState camera, RenderTarget target, boolean showsBuffer) {
        this.area = null;
        this.isActive = SunflowerConfig.HANDLER.instance().tracedHands && !showsBuffer;
        if (!this.isActive) {
            return;
        }
        HandSubmitter submitter = (HandSubmitter) Minecraft.getInstance().gameRenderer;
        Projection projection = submitter.sunflower$handProjection();
        if (projection == null) {
            return;
        }

        // render3dHud sets up the same projection later. Minecraft keeps the matrix until its parameters change.
        projection.setupPerspective(NEAR_PLANE, camera.depthFar, camera.hudFov, target.width, target.height);

        // Submit once in vanilla's hand space. Only the vertices for tracing move to the predicted view.
        Matrix4f placement = view.fromOverlay(projection.getMatrix(new Matrix4f()));
        Matrix4f rotation = view.viewToWorld();
        Matrix4f position = new Matrix4f(rotation).scale(SCALE).mul(camera.viewRotationMatrix);
        HandPlacement hand = new HandPlacement(position, rotation.mul(camera.viewRotationMatrix), placement,
                view.worldToClip());
        this.scene.beginHand(hand);
        submitter.sunflower$submitHands(this.scene);
        this.scene.endObject();
        this.area = hand.area(target.width, target.height);
    }
}
