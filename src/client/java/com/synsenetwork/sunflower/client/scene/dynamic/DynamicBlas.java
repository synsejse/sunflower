package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;

import java.util.List;

/**
 * This frame's dynamic triangles of one instance mask and culling mode. Vertices are relative to the camera, so the
 * instance needs no transform, and the addresses are the starts of the buffers that all dynamic geometry shares.
 */
public record DynamicBlas(
        AccelerationStructure structure,
        int mask,
        boolean twoSided,
        long vertexAddress,
        long previousPositionAddress,
        List<Geometry> geometries) {

    public record Geometry(DynamicMesh.Bucket bucket, int firstVertex, int triangleCount) {
        int vertexCount() {
            return this.triangleCount * DynamicMesh.VERTICES_PER_TRIANGLE;
        }
    }
}
