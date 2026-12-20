package com.synsenetwork.sunflower.client.mixin.client.renderer.extract;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.EntityExtraction;
import com.synsenetwork.sunflower.client.scene.section.SectionCompileScheduler;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Shares section snapshots and the entity walk with vanilla before the frame reaches the renderer. */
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

    @Unique
    private @Nullable EntityExtraction sunflower$entities;

    @Unique
    private final SectionCompileScheduler sunflower$scheduler = new SectionCompileScheduler();

    /** LevelRenderState has already reset the lists, including when the player just switched weather off. */
    @WrapWithCondition(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;extractRenderState("
                    + "Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;"
                    + "Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V"))
    private boolean sunflower$needsWeather(WeatherEffectRenderer weather, ClientLevel level, float partialTicks,
                                            Vec3 camera, WeatherRenderState state) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || renderer.needsWeatherColumns();
    }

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

    @WrapMethod(method = "extractVisibleEntities")
    private void sunflower$extractEntities(Camera camera, Frustum frustum, DeltaTracker deltaTracker,
                                            LevelRenderState output, Operation<Void> original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled() || camera.isPanoramicMode()) {
            original.call(camera, frustum, deltaTracker, output);
            return;
        }

        this.sunflower$entities = renderer.dynamic().entities();
        try {
            this.sunflower$entities.extract(this.level, this.levelRenderer.entityRenderDispatcher(), camera.position(),
                    renderer.entityLights(), deltaTracker.getGameTimeDeltaPartialTick(false),
                    () -> original.call(camera, frustum, deltaTracker, output));
        } finally {
            this.sunflower$entities = null;
        }
    }

    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/DeltaTracker;getGameTimeDeltaPartialTick(Z)F"))
    private float sunflower$visitEntity(float partialTick, @Local Entity entity) {
        if (this.sunflower$entities != null) {
            this.sunflower$entities.visit(entity, partialTick);
        }
        return partialTick;
    }

    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity("
                    + "Lnet/minecraft/world/entity/Entity;F)"
                    + "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
    private EntityRenderState sunflower$tagEntity(EntityRenderState state) {
        if (this.sunflower$entities != null) {
            this.sunflower$entities.finishEntity(state);
        }
        return state;
    }
}
