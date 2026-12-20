package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageMesher;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.material.TranslucentMaterials;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;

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
    private final GreedyMesher greedy = new GreedyMesher();
    private final SectionMaterials materials = new SectionMaterials();
    /** Of the block whose quads come next. */
    private SurfaceMaterial material = SurfaceMaterial.UNKNOWN;

    public SectionMaterialRecorder(RenderSectionRegion region, SectionPos section, MaterialClassifier classifier,
                                   FoliageClassifier foliageClassifier) {
        this.region = region;
        this.section = section;
        this.classifier = classifier;
        this.foliage = new FoliageMesher(foliageClassifier, region, section);
    }

    /** All quads up to now belong to the blocks before this one. */
    public void beginBlock(BlockState state, Map<ChunkSectionLayer, BufferBuilder> layers) {
        if (state.isAir()) {
            return;
        }

        this.materials.assign(layers, this.material);
        this.material = this.classifier.block(state);
    }

    /** A block's fluid comes before its model. */
    public void endFluid(BlockState state, Map<ChunkSectionLayer, BufferBuilder> layers) {
        if (state.getFluidState().isEmpty()) {
            return;
        }

        this.materials.assign(layers, this.classifier.block(state.getFluidState().createLegacyBlock()));
    }

    public void beginModel(BlockState state, Map<ChunkSectionLayer, BufferBuilder> layers) {
        this.overlays.beginBlock(layers);
        this.foliage.beginBlock(state, layers);
    }

    public void endModel(BlockPos pos, Map<ChunkSectionLayer, BufferBuilder> layers) {
        this.overlays.endBlock(layers);
        this.foliage.endBlock(pos, layers);
    }

    public void endBlocks(Map<ChunkSectionLayer, BufferBuilder> layers) {
        this.materials.assign(layers, this.material);
    }

    /** Puts what it found into the results and their vertices, which vanilla has not uploaded yet. */
    public void finish(SectionCompiler.Results results) {
        ((SectionMaterials.Holder) (Object) results).sunflower$setMaterials(this.materials);
        // Before the foliage, which changes the order of the quads.
        this.overlays.finish(results.renderedLayers);
        this.foliage.finish(results.renderedLayers, this.materials);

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

        MeshData translucent = results.renderedLayers.get(ChunkSectionLayer.TRANSLUCENT);
        if (translucent != null) {
            new TranslucentMaterials(this.region, this.section).mark(translucent);
        }
    }
}
