package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import com.synsenetwork.sunflower.client.scene.section.LightWord;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.List;

/**
 * Inspect the saved faces of what {@code DistantTerrainScenes} builds above the pool: blocks that aren't cubes are
 * drawn as far as their models cover their sides, and what covers too little stays out.
 */
public final class VoxyBuildings {
    /** Tile coordinates of the blocks, which stand in the tile at x = 64, z = -64. */
    private static final int ROW = 6;
    private static final int PANE_ROW = 9;
    private static final int FENCE_ROW = 12;
    private static final int CROP_ROW = 14;
    private static final int FLOOR = 140;
    /** The bottom of the topmost blocks of water in the pool. */
    private static final int POOL_SURFACE = 62;
    /** The bit of the neighbour one column further along +X, in the plane of a face along Z. */
    private static final int EAST_NEIGHBOUR = 1 << 4;

    public void check(ClientLevel level) {
        List<DistantFace> faces;
        try (VoxyWorld source = new VoxyWorld(level, ChunkPos.ZERO, 0)) {
            DistantTile tile = new DistantTile(64, -64);
            DistantTile.Sampling sampling = new DistantTile.Sampling(1, 1, 1, 1, 1);
            DistantSurface surface = source.read(tile, sampling, null);
            if (source.read(tile, sampling, surface) != surface) {
                throw new AssertionError("A repeat read of the building replaced unchanged faces");
            }
            faces = List.of(DistantFace.of(surface));
        }

        // Two blocks of glass are one wall, which shaders draw without a frame between them.
        DistantFace glass = this.face(faces, Blocks.TINTED_GLASS, 2, ROW, Direction.NORTH);
        if ((glass.connections() & EAST_NEIGHBOUR) == 0) {
            throw new AssertionError("Tinted glass isn't joined to the glass beside it: " + glass);
        }
        if (faces.stream().anyMatch(face -> face.state().is(Blocks.TINTED_GLASS) && face.x() == 2
                && face.direction() == Direction.EAST)) {
            throw new AssertionError("Face between two blocks of tinted glass");
        }

        DistantFace slabTop = this.face(faces, Blocks.STONE_SLAB, 5, ROW, Direction.UP);
        DistantFace slabSide = this.face(faces, Blocks.STONE_SLAB, 5, ROW, Direction.SOUTH);
        if (slabTop.top() != FLOOR + 0.5F || slabSide.top() != FLOOR + 0.5F) {
            throw new AssertionError("A slab isn't half a block high: " + slabTop + ", " + slabSide);
        }
        if (this.face(faces, Blocks.OAK_STAIRS, 7, ROW, Direction.UP).top() != FLOOR + 1) {
            throw new AssertionError("Stairs aren't a whole block high");
        }
        DistantFace snow = this.face(faces, Blocks.SNOW, 14, PANE_ROW, Direction.UP);
        if (snow.top() != FLOOR + 0.125F) {
            throw new AssertionError("Snow isn't as thin as it is: " + snow);
        }
        for (int x = 3; x <= 5; x++) {
            this.checkDepth(this.face(faces, Blocks.GLASS_PANE, x, PANE_ROW, Direction.NORTH), 0.375F);
        }

        // Crops hide the brown of their farmland, and vines cling to their wall.
        for (Direction side : Direction.Plane.HORIZONTAL) {
            this.checkDepth(this.face(faces, Blocks.WHEAT, 2, CROP_ROW, side), 0.25F);
        }
        this.checkDepth(this.face(faces, Blocks.VINE, 9, CROP_ROW + 1, Direction.SOUTH), 0.875F);
        if (faces.stream().anyMatch(face -> face.state().is(Blocks.VINE) && face.direction() != Direction.SOUTH)) {
            throw new AssertionError("A vine has more than the side that looks away from its wall");
        }
        DistantFace petals = this.face(faces, Blocks.PINK_PETALS, 11, CROP_ROW, Direction.UP);
        if (Math.abs(petals.top() - FLOOR - 0.1875F) > 0.01F) {
            throw new AssertionError("Petals aren't as low as they are: " + petals);
        }
        if (faces.stream().anyMatch(face -> face.state().is(Blocks.WATER) && face.top() < POOL_SURFACE)) {
            throw new AssertionError("Plants under water cut holes into it");
        }
        // The corner of two panes isn't drawn, but the pane beside it has no frame there.
        if ((this.face(faces, Blocks.GLASS_PANE, 9, PANE_ROW, Direction.NORTH).connections() & EAST_NEIGHBOUR) == 0) {
            throw new AssertionError("A pane isn't joined to the corner beside it");
        }
        for (Block thin : new Block[]{Blocks.OAK_FENCE, Blocks.IRON_CHAIN, Blocks.COBWEB, Blocks.SHORT_GRASS,
                Blocks.OAK_PRESSURE_PLATE}) {
            if (faces.stream().anyMatch(face -> face.state().is(thin))) {
                throw new AssertionError("Drawn though it covers too little: " + thin);
            }
        }

        // Flowers are left out, but the ground below takes on some of their color.
        DistantFace flowerBed = faces.stream()
                .filter(face -> face.state().is(Blocks.DIRT) && face.x() == 14 && face.z() == CROP_ROW
                        && face.direction() == Direction.UP)
                .findFirst().orElseThrow(() -> new AssertionError("No ground below the flower"));
        if (!flowerBed.isCovered() || ARGB.blue(flowerBed.tint()) <= ARGB.red(flowerBed.tint())) {
            throw new AssertionError("The ground below a blue flower isn't bluer from afar: " + flowerBed);
        }

        // Tinted glass takes the layer of its model and the shaders' glass, like the full-detail sections.
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        DistantMaterials materials = new DistantMaterials(renderer.materials(), renderer.foliageClassifier());
        DistantMaterials.Material tinted = materials.get(Blocks.TINTED_GLASS.defaultBlockState(), Direction.NORTH);
        if (tinted.layer() != ChunkSectionLayer.TRANSLUCENT || !tinted.joinsGlass()
                || tinted.lightTags() >> 8 != TranslucentBlock.TINTED_GLASS.ordinal()) {
            throw new AssertionError("Tinted glass isn't translucent glass from afar: " + tinted);
        }

        // Voxels of two blocks and more have the ground instead of the snow on it.
        DistantMaterials.Material snowy = materials.get(
                Blocks.GRASS_BLOCK.defaultBlockState().setValue(BlockStateProperties.SNOWY, true), Direction.UP);
        if (snowy.surface() != renderer.materials().block(Blocks.SNOW.defaultBlockState())) {
            throw new AssertionError("Snowy grass isn't white from afar: " + snowy);
        }

        // The grass on the sides of a grass block has the color of the biome too.
        DistantMaterials.Material grass = materials.get(Blocks.GRASS_BLOCK.defaultBlockState(), Direction.UP);
        DistantMaterials.Material grassSide = materials.get(Blocks.GRASS_BLOCK.defaultBlockState(), Direction.NORTH);
        if (!grassSide.tinted() || grassSide.fringe() != grass.sprite()
                || (grassSide.lightTags() & LightWord.FRINGE_BIT) == 0) {
            throw new AssertionError("Grass doesn't hang over the side of its block from afar: " + grassSide);
        }
    }

    /** @param depth how far inside the block the side has to stand, in blocks */
    private void checkDepth(DistantFace face, float depth) {
        if (face.inset() != depth * DistantShape.INSET_STEPS) {
            throw new AssertionError("Not " + depth + " blocks deep: " + face);
        }
    }

    private DistantFace face(List<DistantFace> faces, Block block, int x, int z, Direction direction) {
        return faces.stream()
                .filter(face -> face.state().is(block) && face.x() == x && face.z() == z
                        && face.direction() == direction && face.bottom() >= FLOOR && face.bottom() < FLOOR + 1)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No " + direction + " face of " + block + " at " + x + ", " + z));
    }
}
