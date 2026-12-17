package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;

/** Vanilla's {@code GameRenderer}, which knows when to show the player's own hands. */
public interface HandSubmitter {
    /**
     * Submits the hands and what they hold as vanilla would, or nothing while it doesn't show them.
     *
     * @param poses from the camera's view space
     */
    void sunflower$submitHands(PoseStack poses, SubmitNodeCollector collector);
}
