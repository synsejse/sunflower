package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A decoded face for assertions on the packed surface. X and Z are blocks from the tile's origin, heights are
 * absolute. Its render layer and material come from the block's model where it is meshed, see
 * {@link DistantMaterials}.
 *
 * @param bottom      lower edge of a side, and the height of a bottom face; the voxel's box for a top face
 * @param size        width in blocks: the finer of the two voxels that the face lies between
 * @param tint        biome colour as 0xRRGGBB, or what a flower makes of it
 * @param isCovered   whether something that isn't drawn grows on it
 * @param light       Voxy's light byte of the voxel in front: sky light in the low nibble, block light in the high one
 * @param top         upper edge of a side, and the height of a top face
 * @param connections which of the eight voxels around this one in the plane of the face are the same block, as
 *                    {@code TranslucentMaterials.connections} has them for glass
 * @param inset       how deep inside the voxel a side stands, see {@link DistantShape#inset}
 */
record DistantFace(int x, float bottom, int z, int size, Direction direction, BlockState state, int tint,
                   boolean isCovered, int light, float top, int connections, int inset) {
    static DistantFace[] of(DistantSurface surface) {
        DistantFace[] faces = new DistantFace[surface.count()];
        for (int i = 0; i < faces.length; i++) {
            faces[i] = new DistantFace(surface.x(i), surface.bottom(i), surface.z(i), surface.size(i),
                    surface.direction(i), surface.state(i), surface.tint(i), surface.isCovered(i), surface.light(i),
                    surface.top(i), surface.connections(i), surface.inset(i));
        }
        return faces;
    }
}
