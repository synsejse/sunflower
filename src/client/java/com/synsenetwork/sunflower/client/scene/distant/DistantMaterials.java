package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.SpriteBounds;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import com.synsenetwork.sunflower.client.scene.section.LightWord;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each side of a block state looks like from afar, from the models of one resource reload: the sprite, layer and
 * material of the quad that shows most of itself that way, as vanilla's sections would have them. Meshes keep the atlas
 * coordinates that these give, so a reload has to rebuild them: see {@link #isCurrent}. Any thread: the mesh worker and
 * the render thread both mesh with it.
 */
final class DistantMaterials {
    /**
     * @param lightTags  the bits above the light in the light word that every vertex of the side has: the
     *                   {@link TranslucentBlock} of a translucent side, the foliage shading of any other
     * @param joinsGlass whether shaders leave out the frame towards the same glass, so that the face's connections go
     *                   into the light word too
     * @param fringe     what the upper edge of the side looks like: the top of the block, where grass hangs over it.
     *                   Null for all others. The tint is that of the fringe then.
     */
    record Material(TextureAtlasSprite sprite, boolean tinted, ChunkSectionLayer layer, int lightTags,
                    boolean joinsGlass, SurfaceMaterial surface, @Nullable TextureAtlasSprite fringe) {
    }

    private static final Direction[] DIRECTIONS = Direction.values();
    /** How far down a side what hangs over from the top may reach. */
    private static final float MAX_FRINGE_HEIGHT = 0.5F;

    private final MaterialClassifier classifier;
    private final FoliageClassifier foliage;
    /** Vanilla makes a new set on every resource reload. */
    private final BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
    private final Map<BlockState, Material[]> materials = new ConcurrentHashMap<>();

    DistantMaterials(MaterialClassifier classifier, FoliageClassifier foliage) {
        this.classifier = classifier;
        this.foliage = foliage;
    }

    boolean isCurrent() {
        return Minecraft.getInstance().getModelManager().getBlockStateModelSet() == this.models;
    }

    Material get(BlockState state, Direction direction) {
        Material[] faces = this.materials.get(state);
        if (faces == null) {
            faces = this.materials.computeIfAbsent(state, this::resolve);
        }
        return faces[direction.ordinal()];
    }

    private Material[] resolve(BlockState state) {
        DistantMaterials.Material[] faces = new Material[DIRECTIONS.length];
        if (DistantShape.isFluid(state)) {
            SurfaceMaterial surface = this.classifier.block(state.getFluidState().createLegacyBlock());
            FluidModel fluid =
                    Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(state.getFluidState());
            TranslucentBlock block = TranslucentBlock.of(state.getFluidState());
            int tags = fluid.layer().translucent() ? block.ordinal() << LightWord.TRANSLUCENT_BLOCK_SHIFT : 0;
            Arrays.fill(faces, new Material(fluid.stillMaterial().sprite(), fluid.tintSource() != null, fluid.layer(),
                    tags, false, surface, null));
            return faces;
        }

        SurfaceMaterial surface = this.classifier.block(state);
        BlockStateModel model = this.models.get(state);
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(0), parts);
        TranslucentBlock block = TranslucentBlock.of(state);
        int shading = this.foliage.stillShading(state);
        for (Direction direction : DIRECTIONS) {
            // A side's own quads come first, then those inside the block that face the same way, as panes have. The
            // cones that some mods lay over leaves have a quad as large as that of the leaves, but it is mostly empty.
            BakedQuad largest = null;
            float largestArea = 0;
            boolean hasFringe = false;
            for (BlockStateModelPart part : parts) {
                for (Direction culling : new Direction[]{direction, null}) {
                    for (BakedQuad quad : part.getQuads(culling)) {
                        if (quad.direction() != direction) {
                            continue;
                        }
                        SpriteContents texture = quad.materialInfo().sprite().contents();
                        SpriteBounds bounds = ((SpriteBounds.Holder) texture).sunflower$bounds();
                        float area = QuadBounds.of(quad).area(direction.getAxis()) * bounds.coverage();
                        if (area > largestArea) {
                            largest = quad;
                            largestArea = area;
                        }
                        hasFringe |= quad.materialInfo().isTinted() && bounds.minY() == 0
                                && bounds.maxY() <= MAX_FRINGE_HEIGHT;
                    }
                }
            }

            if (largest == null) {
                faces[direction.ordinal()] = new Material(model.particleMaterial().sprite(), false,
                        ChunkSectionLayer.SOLID, shading, false, surface, null);
                continue;
            }
            BakedQuad.MaterialInfo info = largest.materialInfo();
            // Canopies are hollow here, so the sky behind them would show through the holes of leaves. Without holes,
            // the textures are dark there, as for vanilla's setting without cutout leaves.
            ChunkSectionLayer layer = ModelBlockRenderer.forceOpaque(false, state)
                    ? ChunkSectionLayer.SOLID : info.layer();
            boolean translucent = layer.translucent();
            // The texture of a grass block's side has grass of one color, which vanilla covers with that of the biome.
            DistantMaterials.Material top = faces[Direction.UP.ordinal()];
            boolean isFringed = hasFringe && direction.getAxis().isHorizontal() && !info.isTinted()
                    && layer == ChunkSectionLayer.SOLID && top.tinted();
            int tags = translucent ? block.ordinal() << LightWord.TRANSLUCENT_BLOCK_SHIFT
                    : isFringed ? shading | LightWord.FRINGE_BIT : shading;
            faces[direction.ordinal()] = new Material(info.sprite(), info.isTinted() || isFringed, layer, tags,
                    translucent && block.isGlass(), surface, isFringed ? top.sprite() : null);
        }
        // Voxels of more than one block leave out the snow on top, below which grass has no color.
        if (state.getValueOrElse(BlockStateProperties.SNOWY, false)) {
            faces[Direction.UP.ordinal()] =
                    this.resolve(Blocks.SNOW.defaultBlockState())[Direction.UP.ordinal()];
        }
        return faces;
    }
}
