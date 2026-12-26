package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;

/** The box around a quad of a block's model, in blocks from the block's corner. Most quads lie along its axes. */
record QuadBounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
    /** Rounding aside, flat ones have none. */
    private static final float MAX_THICKNESS = 1e-4F;
    /** From any side, in square blocks. The stems of petals have a hundredth, the quads of grass more than half. */
    private static final float MAX_SMALL_AREA = 1 / 16F;

    static QuadBounds of(BakedQuad quad) {
        float minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
            Vector3fc position = quad.position(vertex);
            minX = Math.min(minX, position.x());
            minY = Math.min(minY, position.y());
            minZ = Math.min(minZ, position.z());
            maxX = Math.max(maxX, position.x());
            maxY = Math.max(maxY, position.y());
            maxZ = Math.max(maxZ, position.z());
        }
        return new QuadBounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Of the side that faces along {@code axis}, in square blocks. */
    float area(Direction.Axis axis) {
        return switch (axis) {
            case X -> (this.maxY - this.minY) * (this.maxZ - this.minZ);
            case Y -> (this.maxX - this.minX) * (this.maxZ - this.minZ);
            case Z -> (this.maxX - this.minX) * (this.maxY - this.minY);
        };
    }

    /** Of the quad itself, level or upright, in square blocks. Upright ones may stand diagonally in the box. */
    float quadArea() {
        float height = this.maxY - this.minY;
        if (height < MAX_THICKNESS) {
            return this.area(Direction.Axis.Y);
        }
        return (float) Math.hypot(this.maxX - this.minX, this.maxZ - this.minZ) * height;
    }

    /** Whether the quad lies in a plane along the block's axes. */
    boolean isFlat() {
        float thickness = Math.min(this.maxX - this.minX, Math.min(this.maxY - this.minY, this.maxZ - this.minZ));
        return thickness < MAX_THICKNESS;
    }

    boolean isLarge() {
        return Math.max(this.area(Direction.Axis.X), Math.max(this.area(Direction.Axis.Y), this.area(Direction.Axis.Z)))
                > MAX_SMALL_AREA;
    }

    /** How far it is from the side of the block that {@code direction} points to. */
    float depth(Direction direction) {
        return switch (direction) {
            case DOWN -> this.minY;
            case UP -> 1 - this.maxY;
            case NORTH -> this.minZ;
            case SOUTH -> 1 - this.maxZ;
            case WEST -> this.minX;
            case EAST -> 1 - this.maxX;
        };
    }

    /** Whether the point lies in the box when looked at along {@code axis}, whose own coordinate doesn't count. */
    boolean covers(Direction.Axis axis, float x, float y, float z) {
        return (axis == Direction.Axis.X || x > this.minX && x < this.maxX)
                && (axis == Direction.Axis.Y || y > this.minY && y < this.maxY)
                && (axis == Direction.Axis.Z || z > this.minZ && z < this.maxZ);
    }
}
