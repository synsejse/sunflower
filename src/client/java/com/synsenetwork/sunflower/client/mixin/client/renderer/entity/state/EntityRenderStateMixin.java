package com.synsenetwork.sunflower.client.mixin.client.renderer.entity.state;

import com.synsenetwork.sunflower.client.scene.dynamic.DynamicEntityTag;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Lets {@link LevelExtractorMixin} pass on which entity a state belongs to, which vanilla has no need for. */
@Mixin(EntityRenderState.class)
public abstract class EntityRenderStateMixin implements DynamicEntityTag {
    @Unique
    private int sunflower$entityId;
    @Unique
    private boolean sunflower$shadowOnly;

    @Override
    public int sunflower$entityId() {
        return this.sunflower$entityId;
    }

    @Override
    public void sunflower$setEntityId(int entityId) {
        this.sunflower$entityId = entityId;
    }

    @Override
    public boolean sunflower$shadowOnly() {
        return this.sunflower$shadowOnly;
    }

    @Override
    public void sunflower$setShadowOnly(boolean shadowOnly) {
        this.sunflower$shadowOnly = shadowOnly;
    }
}
