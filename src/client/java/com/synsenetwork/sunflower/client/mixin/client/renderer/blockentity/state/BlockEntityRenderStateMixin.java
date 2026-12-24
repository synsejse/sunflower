package com.synsenetwork.sunflower.client.mixin.client.renderer.blockentity.state;

import com.synsenetwork.sunflower.client.scene.dynamic.OutOfViewTag;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Vanilla only extracts block entities in view, so its states don't say. */
@Mixin(BlockEntityRenderState.class)
public abstract class BlockEntityRenderStateMixin implements OutOfViewTag {
    @Unique
    private boolean sunflower$outOfView;

    @Override
    public boolean sunflower$isOutOfView() {
        return this.sunflower$outOfView;
    }

    @Override
    public void sunflower$setOutOfView(boolean outOfView) {
        this.sunflower$outOfView = outOfView;
    }
}
