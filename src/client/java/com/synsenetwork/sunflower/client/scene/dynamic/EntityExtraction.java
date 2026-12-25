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
 * Follows vanilla's entity loop before culling, so that entity lights and the shadows of entities that the camera
 * can't see come from the same walk and partial ticks as vanilla's render states. Only an entity that vanilla passes
 * over can still be pending at the next iteration. Holds those out of view until submission.
 */
public final class EntityExtraction {
    /** In blocks. Farther away, what is out of view casts no shadows into it and no longer shows in mirrors. */
    static final int OUT_OF_VIEW_DISTANCE = 48;

    /**
     * What one walk over vanilla's entities works with.
     *
     * @param omitted who is left out altogether, if anyone
     * @param lights  {@code null} while they are off
     */
    private record Walk(EntityRenderDispatcher dispatcher, Vec3 camera, @Nullable Entity omitted,
                        @Nullable EntityLights lights) {
    }

    /** Entities that vanilla doesn't draw but that light still meets. */
    private final List<EntityRenderState> outOfView = new ArrayList<>();
    /** {@code null} outside of vanilla's entity walk. */
    private @Nullable Walk walk;
    /** The entity that vanilla is deciding on, and the partial tick that it chose for it. */
    private @Nullable Entity pending;
    private float partialTick;

    /**
     * Runs vanilla's walk over the visible entities, which calls {@link #visit} and {@link #finishEntity}.
     *
     * @param omitted who gets neither a shadow nor a light. Vanilla mustn't show them either.
     */
    public void extract(ClientLevel level, EntityRenderDispatcher dispatcher, Vec3 camera, @Nullable Entity omitted,
                        EntityLights lights, float worldPartialTick, Runnable visibleEntities) {
        boolean collectsLights = SunflowerConfig.HANDLER.instance().entityDynamicLights;
        if (collectsLights) {
            lights.beginFrame(level);
        } else {
            lights.clear();
        }

        this.outOfView.clear();
        this.walk = new Walk(dispatcher, camera, omitted, collectsLights ? lights : null);
        try {
            visibleEntities.run();
            this.finishEntity(null);
        } finally {
            this.walk = null;
            this.pending = null;
        }

        if (collectsLights) {
            lights.finish(worldPartialTick, camera);
        }
    }

    /** Only world entities go through the collector that discards vanilla's projected shadows. */
    public boolean isExtracting() {
        return this.walk != null;
    }

    /** Vanilla is about to decide whether the camera sees this entity. Nothing outside of {@link #extract}. */
    public void visit(Entity entity, float partialTick) {
        if (this.walk == null) {
            return;
        }

        this.finishEntity(null);
        if (entity == this.walk.omitted) {
            return;
        }

        this.pending = entity;
        this.partialTick = partialTick;
    }

    /** A null state means the camera skipped this entity. Its light and shadow can still reach the picture. */
    public void finishEntity(@Nullable EntityRenderState state) {
        Entity entity = this.pending;
        Walk walk = this.walk;
        if (entity == null || walk == null) {
            return;
        }

        this.pending = null;
        Vec3 camera = walk.camera;
        // What is invisible still shows what it wears or holds.
        if (state == null && !entity.isSpectator()
                && entity.distanceToSqr(camera) <= OUT_OF_VIEW_DISTANCE * OUT_OF_VIEW_DISTANCE
                && entity.shouldRender(camera.x, camera.y, camera.z)) {
            // As vanilla does, since a new entity has no previous position to interpolate from.
            if (entity.tickCount == 0) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
            }

            state = walk.dispatcher.extractEntity(entity, this.partialTick);
            ((DynamicEntityTag) state).sunflower$setOutOfView(true);
            this.outOfView.add(state);
        }

        if (state != null) {
            ((DynamicEntityTag) state).sunflower$setEntityId(entity.getId());
        }
        if (walk.lights != null) {
            walk.lights.collect(entity, this.partialTick, camera);
        }
    }

    /** Entities to submit on top of vanilla's, collected anew while vanilla extracts a frame. */
    public List<EntityRenderState> outOfView() {
        return this.outOfView;
    }

    void clear() {
        this.outOfView.clear();
    }
}
