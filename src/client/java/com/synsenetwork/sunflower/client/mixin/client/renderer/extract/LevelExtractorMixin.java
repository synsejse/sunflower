package com.synsenetwork.sunflower.client.mixin.client.renderer.extract;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicEntityTag;
import com.synsenetwork.sunflower.client.scene.section.SectionCompileScheduler;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin {
    @Shadow
    @Final
    private Minecraft minecraft;
    @Shadow
    @Final
    private LevelRenderer levelRenderer;
    @Shadow
    @Final
    private LevelRenderState levelRenderState;
    @Shadow
    private ClientLevel level;
    @Shadow
    private SectionUpdateTracker sectionUpdateTracker;

    /** Beyond this distance in blocks, entities outside the view stop casting shadows into it. */
    @Unique
    private static final double SUNFLOWER$HIDDEN_SHADOW_DISTANCE = 48;

    @Unique
    private final SectionCompileScheduler sunflower$scheduler = new SectionCompileScheduler();

    /** Visible and hidden sections share neighbors, but only within this extraction. */
    @ModifyExpressionValue(method = "extract", at = @At(value = "NEW",
            target = "Lnet/minecraft/client/renderer/chunk/RenderRegionCache;"))
    private RenderRegionCache sunflower$shareRegions(RenderRegionCache cache,
                                                    @Share("regions") LocalRef<RenderRegionCache> regions) {
        regions.set(cache);
        return cache;
    }

    @Inject(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"))
    private void sunflower$compileHiddenSections(DeltaTracker deltaTracker, Camera camera, float partialTicks,
                                                 CallbackInfo ci,
                                                 @Share("regions") LocalRef<RenderRegionCache> regions) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        SectionRenderDispatcher dispatcher = this.levelRenderer.sectionRenderDispatcher();
        if (renderer == null || !renderer.isEnabled() || regions.get() == null || dispatcher == null) {
            return;
        }

        this.sunflower$scheduler.schedule(this.level, this.sectionUpdateTracker, SectionPos.of(camera.position()),
                this.minecraft.options.getEffectiveRenderDistance(), dispatcher.getCompileQueueSize(),
                this.levelRenderState, regions.get());
    }

    @Shadow
    private EntityRenderState extractEntity(Entity entity, float partialTickTime) {
        throw new AssertionError();
    }

    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
    private EntityRenderState sunflower$tagEntity(EntityRenderState state, @Local Entity entity) {
        ((DynamicEntityTag) state).sunflower$setEntityId(entity.getId());
        return state;
    }

    /** Adds what vanilla leaves out because the camera can't see it, though its shadow may be in view. */
    @Inject(method = "extractVisibleEntities", at = @At("TAIL"))
    private void sunflower$extractHiddenShadowCasters(Camera camera, Frustum frustum, DeltaTracker deltaTracker,
                                                      LevelRenderState output, CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        List<EntityRenderState> hidden = renderer.dynamic().hiddenShadowCasters();
        hidden.clear();

        IntSet extracted = new IntOpenHashSet();
        for (EntityRenderState state : output.entityRenderStates) {
            extracted.add(((DynamicEntityTag) state).sunflower$entityId());
        }

        Vec3 eye = camera.position();
        double maxDistanceSqr = SUNFLOWER$HIDDEN_SHADOW_DISTANCE * SUNFLOWER$HIDDEN_SHADOW_DISTANCE;
        for (Entity entity : this.level.entitiesForRendering()) {
            if (extracted.contains(entity.getId()) || entity.isInvisible() || entity.isSpectator()
                    || entity.distanceToSqr(eye) > maxDistanceSqr || !entity.shouldRender(eye.x, eye.y, eye.z)) {
                continue;
            }

            // As vanilla does, since a new entity has no previous position to interpolate from.
            if (entity.tickCount == 0) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
            }

            boolean isFrozen = this.level.tickRateManager().isEntityFrozen(entity);
            EntityRenderState state = this.extractEntity(entity, deltaTracker.getGameTimeDeltaPartialTick(!isFrozen));
            ((DynamicEntityTag) state).sunflower$setEntityId(entity.getId());
            ((DynamicEntityTag) state).sunflower$setShadowOnly(true);
            hidden.add(state);
        }
    }
}
