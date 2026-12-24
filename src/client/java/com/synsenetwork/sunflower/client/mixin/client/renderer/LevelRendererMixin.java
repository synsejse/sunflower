package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.synsenetwork.sunflower.client.mixin.renderpearl.frontend.FrontendRenderPassAccessor;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.post.SelectionOutlinePass;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicCaptureCollector;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Captures what vanilla submits for drawing and keeps it from drawing the world itself. What remains of its main pass
 * goes on top of the traced image: block outline, block breaking, gizmos and the world border. Order-independent
 * transparency is off, see {@link GameRendererMixin}.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin implements ModSky.Source {
    @Shadow
    @Final
    private EntityRenderDispatcher entityRenderDispatcher;
    @Shadow
    private @Nullable SkyRenderer skyRenderer;

    /** What {@code executeSolid} takes this frame. */
    @Unique
    private ChunkSectionsToRender sunflower$sections;
    @Unique
    private PreparedFrame sunflower$features;

    @Shadow
    private void executeSolid(ChunkSectionsToRender sections, PreparedFrame features, RenderPass renderPass) {
        throw new AssertionError();
    }

    @Unique
    private boolean sunflower$isTracing() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isActive();
    }

    @Inject(method = "extractSectionDrawGroups", at = @At("HEAD"), cancellable = true)
    private void sunflower$noTerrain(CallbackInfoReturnable<Integer> cir) {
        if (this.sunflower$isTracing()) {
            cir.setReturnValue(0);
        }
    }

    /** Late enough for vanilla to create its sky renderer, which also computes the sun's position. */
    @Inject(method = "addSkyPass", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;addPass(Ljava/lang/String;)Lcom/mojang/blaze3d/framegraph/FramePass;"),
            cancellable = true)
    private void sunflower$noSky(CallbackInfo ci) {
        if (this.sunflower$isTracing()) {
            ci.cancel();
        }
    }

    /**
     * Hides what mods draw before the terrain, like the sky of BetterEnd. It belongs behind the world, but the traced
     * picture is there already, with what {@link ModSky} has kept of it. ChunkSectionsToRenderMixin ends this.
     */
    @Inject(method = "executeSolid", at = @At("HEAD"))
    private void sunflower$hideBackdrops(CallbackInfo ci, @Local(argsOnly = true) RenderPass renderPass) {
        if (this.sunflower$isTracing() && !SunflowerRenderer.instance().modSky().isDrawing()) {
            // The frontend refuses an empty scissor.
            ((FrontendRenderPassAccessor) renderPass).sunflower$backend().enableScissor(0, 0, 0, 0);
        }
    }

    @Inject(method = "addMainPass", at = @At("HEAD"))
    private void sunflower$keepArguments(CallbackInfo ci, @Local(argsOnly = true) ChunkSectionsToRender sections,
                                         @Local(argsOnly = true) PreparedFrame features) {
        this.sunflower$sections = sections;
        this.sunflower$features = features;
    }

    @Override
    public void sunflower$drawSky(RenderPass renderPass) {
        // Vanilla has none before the first frame that shows a sky, with blindness for example.
        if (this.skyRenderer != null) {
            ((SkyRendererInvoker) this.skyRenderer).sunflower$renderEndSky(renderPass);
        }
        this.executeSolid(this.sunflower$sections, this.sunflower$features, renderPass);
    }

    @WrapWithCondition(method = "executeSolid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid("
                    + "Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean sunflower$noFeaturesInSky(PreparedFrame features, RenderPass renderPass) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || !renderer.modSky().isDrawing();
    }

    /** Everything submitted as a feature goes through the dynamic scene first, except for the block outline. */
    @ModifyVariable(method = "submitFeatures", at = @At("HEAD"), argsOnly = true)
    private SubmitNodeCollector sunflower$captureFeatures(SubmitNodeCollector collector,
                                                          @Local(argsOnly = true) LevelRenderState state) {
        if (!this.sunflower$isTracing()) {
            return collector;
        }

        SunflowerRenderer renderer = SunflowerRenderer.instance();
        renderer.beginCapture(state);
        return renderer.dynamic().collector(collector);
    }

    @WrapOperation(method = "submitEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"))
    private void sunflower$trackEntity(EntityRenderDispatcher dispatcher, EntityRenderState state,
                                       CameraRenderState camera, double x, double y, double z, PoseStack poseStack,
                                       SubmitNodeCollector collector, Operation<Void> submit) {
        if (!(collector instanceof DynamicCaptureCollector capture)) {
            submit.call(dispatcher, state, camera, x, y, z, poseStack, collector);
            return;
        }

        capture.scene().beginEntity(state);
        submit.call(dispatcher, state, camera, x, y, z, poseStack, collector);
        capture.scene().endObject();
    }

    @Inject(method = "submitEntities", at = @At("TAIL"))
    private void sunflower$submitOutOfView(PoseStack poseStack, LevelRenderState levelState,
                                                     SubmitNodeCollector collector, CallbackInfo ci) {
        if (!(collector instanceof DynamicCaptureCollector capture)) {
            return;
        }

        CameraRenderState camera = levelState.cameraRenderState;
        for (EntityRenderState state : capture.scene().entities().outOfView()) {
            capture.scene().beginEntity(state);
            this.entityRenderDispatcher.submit(state, camera, state.x - camera.pos.x, state.y - camera.pos.y,
                    state.z - camera.pos.z, poseStack, collector);
            capture.scene().endObject();
        }
    }

    @WrapOperation(method = "submitBlockEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void sunflower$trackBlockEntity(BlockEntityRenderDispatcher dispatcher, BlockEntityRenderState state,
                                            PoseStack poseStack, SubmitNodeCollector collector,
                                            CameraRenderState camera, Operation<Void> submit) {
        if (!(collector instanceof DynamicCaptureCollector capture)) {
            submit.call(dispatcher, state, poseStack, collector, camera);
            return;
        }

        capture.scene().beginBlockEntity(state);
        submit.call(dispatcher, state, poseStack, collector, camera);
        capture.scene().endObject();
    }

    /** Sunflower consumes the extracted columns directly, before vanilla expands them into vertices. */
    @WrapWithCondition(method = "prepareTranslucents", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;prepare(Lnet/minecraft/world/phys/Vec3;"
                    + "Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V"))
    private boolean sunflower$skipWeatherMesh(WeatherEffectRenderer weather, Vec3 camera, WeatherRenderState state) {
        return !this.sunflower$isTracing();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean sunflower$noWeather(WeatherEffectRenderer weather, WeatherRenderState state,
                                        RenderPass renderPass) {
        return !this.sunflower$isTracing();
    }

    @ModifyExpressionValue(method = {"prepareTranslucents", "executeClassicTransparency"}, at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/state/OptionsRenderState;cloudStatus:Lnet/minecraft/client/CloudStatus;"))
    private CloudStatus sunflower$noClouds(CloudStatus original) {
        return this.sunflower$isTracing() ? CloudStatus.OFF : original;
    }

    @Inject(method = "submitBlockOutline", at = @At("HEAD"), cancellable = true)
    private void sunflower$styleBlockOutline(PoseStack poseStack, SubmitNodeCollector collector,
                                             LevelRenderState state, CallbackInfo ci) {
        if (this.sunflower$isTracing() && SunflowerRenderer.instance().takeSelectionOutline(state)) {
            ci.cancel();
        }
    }

    @ModifyExpressionValue(method = "submitBlockOutline", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/state/WindowRenderState;appropriateLineWidth:F"))
    private float sunflower$thinBlockOutline(float original, @Local(argsOnly = true) LevelRenderState state) {
        return this.sunflower$isTracing() && !state.blockOutlineRenderState.highContrast()
                ? SelectionOutlinePass.LINE_WIDTH_PIXELS
                : original;
    }

    /** Nothing draws translucent terrain in order, so sorting it would be wasted. */
    @Inject(method = "scheduleTranslucentSectionResort", at = @At("HEAD"), cancellable = true)
    private void sunflower$noResort(CallbackInfo ci) {
        if (this.sunflower$isTracing()) {
            ci.cancel();
        }
    }
}
