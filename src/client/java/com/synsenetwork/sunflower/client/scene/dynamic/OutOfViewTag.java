package com.synsenetwork.sunflower.client.scene.dynamic;

/** Whether the camera's rays pass through something. Every {@code BlockEntityRenderState} implements it. */
public interface OutOfViewTag {
    /** What vanilla wouldn't draw, like the player whose eyes the camera looks through. Light still meets it. */
    boolean sunflower$isOutOfView();

    void sunflower$setOutOfView(boolean outOfView);
}
