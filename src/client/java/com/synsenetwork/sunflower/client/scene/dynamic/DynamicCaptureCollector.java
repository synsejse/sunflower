package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.synsenetwork.sunflower.client.mixin.client.renderer.feature.FlameFeatureRendererInvoker;
import com.synsenetwork.sunflower.client.mixin.client.renderer.feature.LeashFeatureRendererInvoker;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.Mesh;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MeshView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.renderer.v1.render.submit.ExtendedItemSubmit;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FlameFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Takes vanilla's feature submissions in place of its own collector. Solid things go into the {@link DynamicScene}
 * right away; text, outlines, cracks and gizmos still go to vanilla, which draws them over the traced image.
 */
public final class DynamicCaptureCollector implements SubmitNodeCollector {
    private static final int UNTINTED = -1;
    private static final int OPAQUE_ALPHA = 255;
    private static final int LEASH_STEPS = 24;
    private static final float LEASH_WIDTH = 0.05f;

    private final DynamicScene scene;
    private final SubmitNodeCollector vanilla;
    /** Asking vanilla for an order creates a draw collection. Leave it absent for fully traced objects. */
    private @Nullable OrderedSubmitNodeCollector overlays;
    /** Where vanilla draws the same surface in several passes, later ones have a higher order. */
    private final int order;
    private final QuadInstance quadInstance = new QuadInstance();

    DynamicCaptureCollector(DynamicScene scene, SubmitNodeCollector vanilla) {
        this(scene, vanilla, vanilla, 0);
    }

    private DynamicCaptureCollector(DynamicScene scene, SubmitNodeCollector vanilla,
                                    @Nullable OrderedSubmitNodeCollector overlays, int order) {
        this.scene = scene;
        this.vanilla = vanilla;
        this.overlays = overlays;
        this.order = order;
    }

    public DynamicScene scene() {
        return this.scene;
    }

    @Override
    public OrderedSubmitNodeCollector order(int order) {
        return new DynamicCaptureCollector(this.scene, this.vanilla, null, order);
    }

    private OrderedSubmitNodeCollector overlays() {
        if (this.overlays == null) {
            this.overlays = this.vanilla.order(this.order);
        }
        return this.overlays;
    }

    @Override
    public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
                                int lightCoords, int overlayCoords, int tintedColor, @Nullable UvMapping uvMapping,
                                int outlineColor) {
        if (outlineColor != 0 && !this.scene.skipsOverlays()) {
            // A model with an outline type only goes to the pass for glowing entities.
            RenderType outlineType = renderType.isOutline() ? renderType : renderType.outline().orElse(null);
            if (outlineType != null) {
                this.overlays().submitModel(model, state, poseStack, outlineType, LightCoordsUtil.FULL_BRIGHT,
                        OverlayTexture.NO_OVERLAY, outlineColor, uvMapping, outlineColor);
            }
        }

        if (renderType.pipeline() == RenderPipelines.GLINT) {
            this.scene.addGlint(model, poseStack.last().pose(), this.scene.materials().glintOf(renderType));
            return;
        }

        DynamicMaterial material = this.scene.materials().of(renderType);
        // Player skins are drawn with blending for the sake of teammates that can see the invisible. The player's own
        // arm comes without the rest of the model.
        boolean isPlayer = model instanceof PlayerModel || this.scene.isHand() && model instanceof Model.Simple;
        if (material != null && isPlayer && ARGB.alpha(tintedColor) == OPAQUE_ALPHA
                && renderType.pipeline() == RenderPipelines.ENTITY_TRANSLUCENT) {
            material = material.withLayer(ChunkSectionLayer.CUTOUT);
        }
        if (renderType.pipeline() == RenderPipelines.ENTITY_CUTOUT_DISSOLVE) {
            material = this.scene.materials().dissolving(renderType, ARGB.alpha(tintedColor));
            tintedColor = ARGB.opaque(tintedColor);
        }

        this.putModel(model, state, poseStack, material, this.order, lightCoords, overlayCoords, tintedColor,
                uvMapping);
    }

    /** In place of {@code BannerRenderer}'s layers, one for each pattern. */
    public <S> void submitPatterns(SpriteGetter sprites, PoseStack poseStack, int lightCoords, int overlayCoords,
                                   Model<S> model, S state, boolean isBanner, DyeColor baseColor,
                                   BannerPatternLayers patterns) {
        DynamicMaterial material = this.scene.materials().patterned(sprites, isBanner, baseColor, patterns);
        this.putModel(model, state, poseStack, material, this.order + 1, lightCoords, overlayCoords, UNTINTED, null);
    }

    private <S> void putModel(Model<? super S> model, S state, PoseStack poseStack, DynamicMaterial material,
                              int layer, int lightCoords, int overlayCoords, int tintedColor,
                              @Nullable UvMapping uvMapping) {
        VertexConsumer consumer = this.scene.consumer(material, layer);
        if (consumer == null) {
            return;
        }

        int firstVertex = this.scene.completeVertices();
        model.setupAnim(state);
        model.renderToBuffer(poseStack, uvMapping != null ? uvMapping.wrap(consumer) : consumer,
                lightCoords, overlayCoords, tintedColor);
        this.scene.endModel(model, poseStack.last().pose(), firstVertex);
    }

    @Override
    public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords, int overlayCoords,
                           int outlineColor, int[] tintLayers, ItemQuads quads,
                           ItemStackRenderState.FoilType foilType) {
        if (outlineColor != 0 && !this.scene.skipsOverlays()) {
            this.overlays().submitCustom(SubmitRenderPhases.OUTLINE, new ItemFeatureRenderer.Submit(
                    poseStack.last().copy(), displayContext, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                    outlineColor, ItemStackRenderState.LayerRenderState.EMPTY_TINTS, quads.all(),
                    ItemStackRenderState.FoilType.NONE));
        }

        this.quadInstance.setLightCoords(lightCoords);
        this.quadInstance.setOverlayCoords(overlayCoords);
        for (BakedQuad quad : quads.all()) {
            RenderType renderType = switch (foilType) {
                case NONE -> quad.materialInfo().itemRenderType();
                case STANDARD -> quad.materialInfo().itemGlintRenderType();
                case SPECIAL -> quad.materialInfo().itemGlintSpecialRenderType();
            };
            this.putTintedQuad(poseStack.last(), quad, renderType, tintLayers);
        }
    }

    /** Fabric's variant for items of mods that bring their own meshes. */
    @Override
    public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords, int overlayCoords,
                           int outlineColor, int[] tintLayers, ItemQuads quads, MeshView mesh,
                           ItemStackRenderState.FoilType foilType) {
        this.submitItem(poseStack, displayContext, lightCoords, overlayCoords, outlineColor, tintLayers, quads,
                foilType);
        if (outlineColor != 0 && !this.scene.skipsOverlays()) {
            this.overlays().submitCustom(SubmitRenderPhases.OUTLINE, new ExtendedItemSubmit(
                    poseStack.last().copy(), displayContext, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                    outlineColor, ItemStackRenderState.LayerRenderState.EMPTY_TINTS, List.of(), mesh,
                    ItemStackRenderState.FoilType.NONE));
        }

        this.putMesh(poseStack.last(), mesh, quad -> {
            // A quad can have its own glint, or none.
            ItemStackRenderState.FoilType quadFoil = quad.foilType() != null ? quad.foilType() : foilType;
            return switch (quadFoil) {
                case NONE -> quad.itemRenderType();
                case STANDARD -> quad.itemGlintRenderType();
                case SPECIAL -> quad.itemGlintSpecialRenderType();
            };
        }, tintLayers, lightCoords, overlayCoords);
    }

    @Override
    public void submitBlockModel(PoseStack poseStack, RenderType renderType, List<BlockStateModelPart> parts,
                                 int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor) {
        this.submitBlockModel(poseStack, layer -> renderType, renderType.hasBlending(), parts, null, tintLayers,
                lightCoords, overlayCoords, outlineColor);
    }

    /** Fabric's variant, which all block models take: it turns vanilla's parts into a mesh as well. */
    @Override
    public void submitBlockModel(PoseStack poseStack, Function<ChunkSectionLayer, RenderType> renderTypes,
                                 boolean translucent, List<BlockStateModelPart> parts, @Nullable Mesh mesh,
                                 int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor) {
        if (outlineColor != 0 && !this.scene.skipsOverlays()) {
            // Given a type without an outline, vanilla would draw the model itself.
            Function<ChunkSectionLayer, RenderType> outlineTypes = layer -> {
                RenderType renderType = renderTypes.apply(layer);
                return renderType.isOutline() ? renderType : renderType.outline().orElse(renderType);
            };
            boolean hasOutline = Arrays.stream(ChunkSectionLayer.values())
                    .allMatch(layer -> outlineTypes.apply(layer).isOutline());
            if (hasOutline) {
                this.overlays().submitBlockModel(poseStack, outlineTypes, translucent, parts, mesh, tintLayers,
                        LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, outlineColor);
            }
        }

        PoseStack.Pose pose = poseStack.last();
        this.quadInstance.setLightCoords(lightCoords);
        this.quadInstance.setOverlayCoords(overlayCoords);
        for (BlockStateModelPart part : parts) {
            for (Direction direction : Direction.values()) {
                for (BakedQuad quad : part.getQuads(direction)) {
                    this.putTintedQuad(pose, quad, renderTypes.apply(quad.materialInfo().layer()), tintLayers);
                }
            }
            for (BakedQuad quad : part.getQuads(null)) {
                this.putTintedQuad(pose, quad, renderTypes.apply(quad.materialInfo().layer()), tintLayers);
            }
        }

        if (mesh != null) {
            this.putMesh(pose, mesh, quad -> renderTypes.apply(quad.chunkLayer()), tintLayers, lightCoords,
                    overlayCoords);
        }
    }

    @Override
    public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState state, int outlineColor) {
        if (outlineColor != 0 && !this.scene.skipsOverlays()) {
            this.overlays().submitCustom(SubmitRenderPhases.OUTLINE, new MovingBlockFeatureRenderer.Submit(
                    new Matrix4f(poseStack.last().pose()), state, outlineColor, false));
        }

        Minecraft minecraft = Minecraft.getInstance();
        boolean cutoutLeaves = minecraft.gameRenderer.gameRenderState().optionsRenderState.cutoutLeaves;
        SurfaceMaterial surface = this.scene.classifier().block(state.blockState);
        boolean forceOpaque = ModelBlockRenderer.forceOpaque(cutoutLeaves, state.blockState);
        BlockQuadOutput output = (x, y, z, quad, instance) -> {
            RenderType renderType = switch (forceOpaque ? ChunkSectionLayer.SOLID : quad.materialInfo().layer()) {
                case SOLID -> RenderTypes.solidMovingBlock();
                case CUTOUT -> RenderTypes.cutoutMovingBlock();
                case TRANSLUCENT -> RenderTypes.translucentMovingBlock();
            };
            poseStack.pushPose();
            poseStack.translate(x, y, z);
            this.putQuad(poseStack.last(), quad, renderType, instance, surface);
            poseStack.popPose();
        };

        BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state.blockState);
        new ModelBlockRenderer(false, false, minecraft.getBlockColors()).tesselateBlock(output, 0, 0, 0, state,
                state.blockPos, state.blockState, model,
                state.blockState.getSeed(state.randomSeedPos));
    }

    private void putTintedQuad(PoseStack.Pose pose, BakedQuad quad, RenderType renderType, int[] tintLayers) {
        int tintIndex = quad.materialInfo().tintIndex();
        this.quadInstance.setColor(tintIndex >= 0 && tintIndex < tintLayers.length ? tintLayers[tintIndex] : UNTINTED);
        this.putQuad(pose, quad, renderType, this.quadInstance,
                this.surfaceOf(quad.materialInfo().sprite()));
    }

    /** Writes a Fabric mesh as Fabric's own renderer would. */
    private void putMesh(PoseStack.Pose pose, MeshView mesh, Function<QuadView, RenderType> renderTypes,
                         int[] tintLayers, int lightCoords, int overlayCoords) {
        AtlasManager atlases = Minecraft.getInstance().getAtlasManager();
        mesh.forEach(quad -> {
            int tintIndex = quad.tintIndex();
            VertexConsumer consumer = this.scene.consumer(this.scene.materials().of(renderTypes.apply(quad)),
                    this.order + tintIndex + 1, this.surfaceOf(atlases.getAtlasOrThrow(quad.atlas().getId())
                            .spriteFinder().find(quad)));
            if (consumer == null) {
                return;
            }

            int tint = tintIndex >= 0 && tintIndex < tintLayers.length ? tintLayers[tintIndex] : UNTINTED;
            for (int i = 0; i < SectionGeometry.VERTICES_PER_QUAD; i++) {
                Vector3fc normal = quad.hasNormal(i) ? quad.copyNormal(i, null) : quad.faceNormal();
                consumer.addVertex(pose, quad.x(i), quad.y(i), quad.z(i))
                        .setColor(ARGB.multiply(quad.color(i), tint))
                        .setUv(quad.u(i), quad.v(i))
                        .setOverlay(overlayCoords)
                        .setLight(quad.emissive() ? LightCoordsUtil.FULL_BRIGHT
                                : LightCoordsUtil.max(quad.lightmap(i), lightCoords))
                        .setNormal(pose, normal.x(), normal.y(), normal.z());
            }
        });
    }

    private SurfaceMaterial surfaceOf(TextureAtlasSprite sprite) {
        return this.scene.classifier().sprite(sprite.contents().name());
    }

    private void putQuad(PoseStack.Pose pose, BakedQuad quad, RenderType renderType, QuadInstance instance,
                         SurfaceMaterial surface) {
        // Flat item models stack their texture layers in one plane, as grass blocks do with their tinted sides.
        int layer = this.order + quad.materialInfo().tintIndex() + 1;
        VertexConsumer consumer = this.scene.consumer(this.scene.materials().of(renderType), layer, surface);
        if (consumer == null) {
            return;
        }

        consumer.putBakedQuad(pose, quad, instance);
    }

    @Override
    public void submitCustomGeometry(PoseStack poseStack, RenderType renderType, CustomGeometryRenderer renderer) {
        boolean isLine = switch (renderType.primitiveTopology()) {
            case LINES, DEBUG_LINES, DEBUG_LINE_STRIP, POINTS -> true;
            default -> false;
        };
        if (isLine || renderType.isOutline()) {
            if (!this.scene.skipsOverlays()) {
                this.overlays().submitCustomGeometry(poseStack, renderType, renderer);
            }
            return;
        }

        DynamicMaterial material = this.scene.materials().of(renderType);
        // Maps are drawn like text, but nothing on them is see-through.
        if (material != null && renderType.pipeline() == RenderPipelines.TEXT) {
            material = material.withLayer(ChunkSectionLayer.CUTOUT);
        }

        VertexConsumer consumer = this.scene.consumer(material, this.order);
        if (consumer == null) {
            return;
        }

        renderer.render(poseStack.last(), consumer);
    }

    @Override
    @SuppressWarnings("deprecation") // The atlas id; vanilla's flame renderer uses it too.
    public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
        RenderType renderType = RenderTypes.entityCutoutCull(TextureAtlas.LOCATION_BLOCKS);
        DynamicMaterial material = this.scene.materials().of(renderType);
        VertexConsumer consumer = this.scene.consumer(material.withSurface(SurfaceMaterial.FIRE), this.order);
        if (consumer == null) {
            return;
        }

        AtlasManager sprites = Minecraft.getInstance().getAtlasManager();
        // Vanilla's method moves the pose it is given.
        FlameFeatureRenderer.Submit submit =
                new FlameFeatureRenderer.Submit(poseStack.last().copy(), renderState, rotation);
        ((FlameFeatureRendererInvoker) new FlameFeatureRenderer()).sunflower$prepare(
                submit, consumer, sprites.get(ModelBakery.FIRE_0), sprites.get(ModelBakery.FIRE_1));
    }

    @Override
    public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leash) {
        VertexConsumer consumer = this.scene.consumer(this.scene.materials().of(RenderTypes.leash()), this.order);
        if (consumer == null) {
            return;
        }

        Vec3 span = leash.end.subtract(leash.start);
        float x = (float) span.x;
        float y = (float) span.y;
        float z = (float) span.z;
        float halfWidth = LEASH_WIDTH / 2 / (float) Math.max(span.horizontalDistance(), 1e-4);
        Matrix4f pose = new Matrix4f(poseStack.last().pose())
                .translate((float) leash.offset.x, (float) leash.offset.y, (float) leash.offset.z);

        // LeashFeatureRenderer's strip: out along one diagonal of the rope, back along the other.
        for (int step = 0; step <= LEASH_STEPS; step++) {
            LeashFeatureRendererInvoker.sunflower$addVertexPair(consumer, pose, x, y, z, LEASH_WIDTH,
                    z * halfWidth, x * halfWidth, step, false, leash);
        }
        for (int step = LEASH_STEPS; step >= 0; step--) {
            LeashFeatureRendererInvoker.sunflower$addVertexPair(consumer, pose, x, y, z, 0,
                    z * halfWidth, x * halfWidth, step, true, leash);
        }
    }

    @Override
    public void submitQuadParticleGroup(QuadParticleRenderState particles) {
        this.scene.captureParticles(particles, this.order);
    }

    /** Vanilla's round blobs under mobs; here they cast real shadows. */
    @Override
    public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
    }

    @Override
    public void submitNameTag(PoseStack poseStack, @Nullable Vec3 nameTagAttachment, int offset, Component name,
                              boolean seeThrough, int lightCoords, CameraRenderState camera) {
        if (this.scene.skipsOverlays()) {
            return;
        }

        this.overlays().submitNameTag(poseStack, nameTagAttachment, offset, name, seeThrough, lightCoords, camera);
    }

    @Override
    public void submitText(PoseStack poseStack, float x, float y, FormattedCharSequence string, boolean dropShadow,
                           Font.DisplayMode displayMode, int lightCoords, int color, int backgroundColor,
                           int outlineColor) {
        if (this.scene.skipsOverlays()) {
            return;
        }

        this.overlays().submitText(poseStack, x, y, string, dropShadow, displayMode, lightCoords, color,
                backgroundColor, outlineColor);
    }

    @Override
    public void submitTextBackground(PoseStack poseStack, float x0, float y0, float x1, float y1, int color,
                                     Font.DisplayMode displayMode, int lightCoords) {
        if (this.scene.skipsOverlays()) {
            return;
        }

        this.overlays().submitTextBackground(poseStack, x0, y0, x1, y1, color, displayMode, lightCoords);
    }

    @Override
    public <S> void submitCrumblingOverlay(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
                                           int lightCoords, int overlayCoords, int tintedColor,
                                           ModelFeatureRenderer.CrumblingOverlay crumblingOverlay) {
        this.overlays().submitCrumblingOverlay(model, state, poseStack, renderType, lightCoords, overlayCoords,
                tintedColor, crumblingOverlay);
    }

    @Override
    public void submitBreakingBlockModel(PoseStack poseStack, List<BlockStateModelPart> parts, int progress,
                                         boolean isBlockTranslucent) {
        this.overlays().submitBreakingBlockModel(poseStack, parts, progress, isBlockTranslucent);
    }

    /** Fabric's variant, which all cracks in blocks take. */
    @Override
    public void submitBreakingBlockModel(PoseStack poseStack, List<BlockStateModelPart> parts, Mesh mesh, int progress,
                                         boolean isBlockTranslucent) {
        this.overlays().submitBreakingBlockModel(poseStack, parts, mesh, progress, isBlockTranslucent);
    }

    @Override
    public void submitShapeOutline(PoseStack poseStack, VoxelShape shape, RenderType renderType, int color,
                                   float width, boolean afterTerrain) {
        this.overlays().submitShapeOutline(poseStack, shape, renderType, color, width, afterTerrain);
    }

    @Override
    public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean onTop) {
        this.overlays().submitGizmoPrimitives(group, camera, onTop);
    }

    /** Other mods' own feature renderers can only draw, so they do so over the traced image. */
    @Override
    public <T extends SubmitNode> void submitCustom(SubmitRenderPhase<T> phase, T node) {
        if (this.scene.skipsOverlays()) {
            return;
        }

        this.overlays().submitCustom(phase, node);
    }
}
