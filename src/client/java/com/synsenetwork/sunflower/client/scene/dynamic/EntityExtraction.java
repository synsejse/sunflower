package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.light.EntityLights;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Follows vanilla's entity loop before culling. Only an entity that vanilla passes over can still be pending at the
 * next iteration. Its shadow needs a render state too, with the same partial tick that vanilla chose for it.
 */
public final class EntityExtraction {
    private static final double HIDDEN_SHADOW_DISTANCE = 48;

    private final List<EntityRenderState> hidden = new ArrayList<>();
    private @Nullable EntityRenderDispatcher dispatcher;
    private @Nullable Entity pending;
    private float partialTick;
    private Vec3 camera = Vec3.ZERO;
    private @Nullable EntityLights lights;

    public void extract(ClientLevel level, EntityRenderDispatcher dispatcher, Vec3 camera, EntityLights lights,
                        float worldPartialTick, Runnable visibleEntities) {
        this.hidden.clear();
        this.dispatcher = dispatcher;
        this.camera = camera;
        try {
            if (SunflowerConfig.HANDLER.instance().entityDynamicLights) {
                this.lights = lights;
                lights.beginFrame(level);
            } else {
                lights.clear();
            }

            visibleEntities.run();
            this.finishEntity(null);
            if (this.lights != null) {
                lights.finish(worldPartialTick, camera);
            }
        } finally {
            this.pending = null;
            this.dispatcher = null;
            this.lights = null;
        }
    }

    /** Only world entities go through the collector that discards vanilla's projected shadows. */
    public boolean isExtracting() {
        return this.dispatcher != null;
    }

    public void visit(Entity entity, float partialTick) {
        this.finishEntity(null);
        this.pending = entity;
        this.partialTick = partialTick;
    }

    /** A null state means the camera skipped this entity. Its light and shadow can still reach the picture. */
    public void finishEntity(@Nullable EntityRenderState state) {
        Entity entity = this.pending;
        if (entity == null) {
            return;
        }

        this.pending = null;
        if (state == null && !entity.isInvisible() && !entity.isSpectator()
                && entity.distanceToSqr(this.camera) <= HIDDEN_SHADOW_DISTANCE * HIDDEN_SHADOW_DISTANCE
                && entity.shouldRender(this.camera.x, this.camera.y, this.camera.z)) {
            // As vanilla does, since a new entity has no previous position to interpolate from.
            if (entity.tickCount == 0) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
            }

            state = this.dispatcher.extractEntity(entity, this.partialTick);
            ((DynamicEntityTag) state).sunflower$setShadowOnly(true);
            this.hidden.add(state);
        }

        if (state != null) {
            ((DynamicEntityTag) state).sunflower$setEntityId(entity.getId());
        }
        if (this.lights != null) {
            this.lights.collect(entity, this.partialTick, this.camera);
        }
    }

    public List<EntityRenderState> hiddenShadowCasters() {
        return this.hidden;
    }

    void clear() {
        this.hidden.clear();
    }
}
