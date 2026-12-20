package com.synsenetwork.sunflower.client.scene.dynamic;

import net.minecraft.client.renderer.Projection;
import org.jspecify.annotations.Nullable;

/** Vanilla's {@code GameRenderer}, which knows when to show the player's own hands. */
public interface HandSubmitter {
    /** The projection shared with the 3D HUD, or null when vanilla hides the hands. */
    @Nullable Projection sunflower$handProjection();

    /** Submits the visible hands in vanilla's unpredicted view space, including the poses used for maps. */
    void sunflower$submitHands(DynamicScene scene);
}
