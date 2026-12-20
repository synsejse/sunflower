package com.synsenetwork.sunflower.client.scene.distant;

import java.util.Arrays;

/**
 * The faces of one tile at one voxel width. The worker hands the array to the render thread and never touches it
 * again. From then on it is only read: by the render thread, and by the mesh worker that meshes it.
 *
 * @param step voxel width in blocks
 */
record DistantSurface(int step, DistantFace[] faces) {
    static DistantSurface empty(int step) {
        return new DistantSurface(step, new DistantFace[0]);
    }

    boolean isEmpty() {
        return this.faces.length == 0;
    }

    /** Whether meshes built from {@code other} would be the same, so that they can stay. */
    boolean sameAs(DistantSurface other) {
        return this.step == other.step && Arrays.equals(this.faces, other.faces);
    }
}
