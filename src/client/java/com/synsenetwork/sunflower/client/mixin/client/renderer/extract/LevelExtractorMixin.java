package com.synsenetwork.sunflower.client.mixin.client.renderer.extract;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.BlockEntityExtraction;
import com.synsenetwork.sunflower.client.scene.material.FallingWater;
import com.synsenetwork.sunflower.client.scene.section.SectionCompileScheduler;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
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
    private LevelRenderer levelRenderer;
    @Shadow
    @Final
    private LevelRenderState levelRenderState;
    @Shadow
    private ClientLevel level;
    @Shadow
    private SectionUpdateTracker sectionUpdateTracker;

    @Shadow
    public abstract void setBlocksDirty(int x0, int y0, int z0, int x1, int y1, int z1);

    @Unique
    private final SectionCompileScheduler sunflower$scheduler = new SectionCompileScheduler();
    @Unique
    private final BlockEntityExtraction sunflower$blockEntities = new BlockEntityExtraction();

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

        this.sunflower$scheduler.schedule(this.level, this.levelRenderer.viewArea(), this.sectionUpdateTracker,
                SectionPos.of(camera.position()), dispatcher.getCompileQueueSize(), this.levelRenderState,
                regions.get());
    }

    /**
     * Distant terrain keeps copies of chunks. Water that falls or no longer does changes the foam around it, farther
     * than vanilla looks for neighbours.
     */
    @Inject(method = "setBlockDirty(Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/block/state/BlockState;)V", at = @At("TAIL"))
    private void sunflower$blockChanged(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.distantTerrain().blockChanged(this.level, pos);
        if (!renderer.isEnabled()
                || FallingWater.isFalling(oldState.getFluidState()) == FallingWater.isFalling(newState.getFluidState())) {
            return;
        }

        // Vanilla adds a block on every side itself.
        int reach = FallingWater.REACH - 1;
        this.setBlocksDirty(pos.getX() - reach, pos.getY(), pos.getZ() - reach,
                pos.getX() + reach, pos.getY(), pos.getZ() + reach);
    }

    /** Entity lights and entities out of view come from vanilla's own walk, see {@code EntityExtraction}. */
    @WrapMethod(method = "extractVisibleEntities")
    private void sunflower$extractEntities(Camera camera, Frustum frustum, DeltaTracker deltaTracker,
                                            LevelRenderState output, Operation<Void> original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled() || camera.isPanoramicMode()) {
            original.call(camera, frustum, deltaTracker, output);
            return;
        }

        renderer.dynamic().entities().extract(this.level, this.levelRenderer.entityRenderDispatcher(),
                camera.position(), renderer.photoMode().hiddenPlayer(), renderer.entityLights(),
                deltaTracker.getGameTimeDeltaPartialTick(false),
                () -> original.call(camera, frustum, deltaTracker, output));
    }

    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/DeltaTracker;getGameTimeDeltaPartialTick(Z)F"))
    private float sunflower$visitEntity(float partialTick, @Local Entity entity) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.dynamic().entities().visit(entity, partialTick);
        }
        return partialTick;
    }

    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity("
                    + "Lnet/minecraft/world/entity/Entity;F)"
                    + "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
    private EntityRenderState sunflower$tagEntity(EntityRenderState state) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.dynamic().entities().finishEntity(state);
        }
        return state;
    }

    @Inject(method = "extractVisibleBlockEntities", at = @At("TAIL"))
    private void sunflower$addBlockEntitiesOutOfView(Camera camera, float partialTick, LevelRenderState output,
                                                     CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled() || camera.isPanoramicMode()) {
            return;
        }

        this.sunflower$blockEntities.addOutOfView(this.level, this.levelRenderer.blockEntityRenderDispatcher(),
                camera.position(), partialTick, output.blockEntityRenderStates);
    }
}
