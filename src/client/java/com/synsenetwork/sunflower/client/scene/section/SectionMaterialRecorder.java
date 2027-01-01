package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.data.GreedyMesh;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import com.synsenetwork.sunflower.client.mixin.blaze3d.vertex.BufferBuilderAccessor;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageMesher;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.TranslucentMaterials;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

import java.util.Map;

import static com.synsenetwork.sunflower.client.data.QuadIndices.VERTICES_PER_QUAD;

/**
 * Follows a mesh worker through one section to find out what each quad is made of, which vanilla's vertices don't say.
 * While the section is meshed it only ever looks at how far the builders have come, since Fabric's renderers replace
 * vanilla's way of filling them. Its meshers then work on the finished vertices.
 */
public final class SectionMaterialRecorder {

    private final RenderSectionRegion region;
    private final SectionPos section;
    private final MaterialClassifier classifier;
    private final OverlayMesher overlays = new OverlayMesher();
    private final FoliageMesher foliage;
    private final GreedyMesher greedy;
    private final SectionMaterials materials = new SectionMaterials();
    private @Nullable TranslucentMaterials translucent;

    public SectionMaterialRecorder(RenderSectionRegion region, SectionPos section, MaterialClassifier classifier,
                                   FoliageClassifier foliageClassifier, GreedyMesher greedy) {
        this.region = region;
        this.section = section;
        this.classifier = classifier;
        this.greedy = greedy;
        this.foliage = new FoliageMesher(foliageClassifier, region, section);
    }

    /** Waterlogged blocks emit twice. {@code fluid} is null for the model, including its translucent parts. */
    public void record(BlockPos pos, BlockState state, @Nullable FluidState fluid,
                       Map<ChunkSectionLayer, BufferBuilder> layers) {
        int firstSolid = this.materials.quadCount(ChunkSectionLayer.SOLID);
        int firstCutout = this.materials.quadCount(ChunkSectionLayer.CUTOUT);
        int firstTranslucent = this.materials.quadCount(ChunkSectionLayer.TRANSLUCENT);
        int endSolid = this.quadCount(layers.get(ChunkSectionLayer.SOLID));
        int endCutout = this.quadCount(layers.get(ChunkSectionLayer.CUTOUT));
        int endTranslucent = this.quadCount(layers.get(ChunkSectionLayer.TRANSLUCENT));
        if (endSolid == firstSolid && endCutout == firstCutout && endTranslucent == firstTranslucent) {
            return;
        }

        SurfaceMaterial material = this.classifier.block(fluid == null ? state : fluid.createLegacyBlock());
        if (endSolid > firstSolid) {
            this.materials.assign(ChunkSectionLayer.SOLID, endSolid, material);
        }
        if (endCutout > firstCutout) {
            this.materials.assign(ChunkSectionLayer.CUTOUT, endCutout, material);
        }
        if (endTranslucent > firstTranslucent) {
            this.materials.assign(ChunkSectionLayer.TRANSLUCENT, endTranslucent, material);
            if (this.translucent == null) {
                this.translucent = new TranslucentMaterials(this.region);
            }
            this.translucent.addBlock(pos, state, fluid, firstTranslucent, endTranslucent);
        }
        if (fluid == null && (endSolid > firstSolid || endCutout > firstCutout)) {
            this.overlays.addBlock(firstSolid, endSolid, firstCutout, endCutout);
            this.foliage.addBlock(pos, state, firstSolid, endSolid, firstCutout, endCutout);
        }
    }

    private int quadCount(@Nullable BufferBuilder builder) {
        return builder == null ? 0 : ((BufferBuilderAccessor) builder).sunflower$vertexCount() / VERTICES_PER_QUAD;
    }

    /** Puts what it found into the results and their vertices, which vanilla has not uploaded yet. */
    public void finish(SectionCompiler.Results results) {
        ((SectionMaterials.Holder) (Object) results).sunflower$setMaterials(this.materials);
        // A renderer can append faces outside the model and fluid calls. They move with their layer too.
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            int end = entry.getValue().drawState().vertexCount() / VERTICES_PER_QUAD;
            if (end > this.materials.quadCount(entry.getKey())) {
                this.materials.assign(entry.getKey(), end, SurfaceMaterial.UNKNOWN);
            }
        }

        // Before the foliage, which changes the order of the quads.
        this.overlays.finish(results.renderedLayers);
        this.foliage.finish(results.renderedLayers, this.materials);

        MeshData cutout = results.renderedLayers.get(ChunkSectionLayer.CUTOUT);
        SelfLitQuads selfLit = new SelfLitQuads(this.region, this.section);
        selfLit.mark(results.renderedLayers.get(ChunkSectionLayer.SOLID));
        selfLit.mark(cutout);
        if (cutout != null) {
            TextureAtlas atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
            new CutoutTrimmer(atlas.spriteFinder())
                    .finish(cutout, this.materials.wavingCount(ChunkSectionLayer.CUTOUT));
        }

        // After the foliage, whose waving quads stay as they are behind the still ones.
        for (ChunkSectionLayer layer : GreedyMesh.LAYERS) {
            MeshData mesh = results.renderedLayers.get(layer);
            if (mesh == null) {
                continue;
            }

            GreedyMesh greedyMesh = this.greedy.build(mesh, this.materials.wavingCount(layer));
            if (greedyMesh != null) {
                this.materials.setGreedyMesh(
                        layer.translucent() ? SectionBlas.Kind.TRANSLUCENT : SectionBlas.Kind.STILL, greedyMesh);
            }
        }

        if (this.translucent != null) {
            this.translucent.mark(results.renderedLayers.get(ChunkSectionLayer.TRANSLUCENT));
        }
    }
}
