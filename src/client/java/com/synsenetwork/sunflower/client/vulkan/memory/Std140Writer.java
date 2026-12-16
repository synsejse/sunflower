package com.synsenetwork.sunflower.client.vulkan.memory;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import java.nio.ByteBuffer;

/**
 * Writes a uniform buffer one member after the other, in the order that the Slang struct declares them in. Each lands
 * where std140 has it, so there are no offsets to keep in step.
 */
public final class Std140Writer {
    private static final int VECTOR_ALIGNMENT = 16;

    private final ByteBuffer out;
    private int position;

    public Std140Writer(ByteBuffer out) {
        this.out = out;
    }

    public Std140Writer put(float value) {
        this.out.putFloat(this.position, value);
        this.position += Float.BYTES;
        return this;
    }

    public Std140Writer put(int value) {
        this.out.putInt(this.position, value);
        this.position += Integer.BYTES;
        return this;
    }

    /** A {@code float2}. */
    public Std140Writer put(float x, float y) {
        return this.align(2 * Float.BYTES).put(x).put(y);
    }

    /** A {@code uint2}. */
    public Std140Writer put(int x, int y) {
        return this.align(2 * Integer.BYTES).put(x).put(y);
    }

    /** A {@code float3}, whose last four bytes may hold the next member. */
    public Std140Writer put(Vector3fc value) {
        return this.align(VECTOR_ALIGNMENT).put(value.x()).put(value.y()).put(value.z());
    }

    public Std140Writer put(Vec3 value) {
        return this.align(VECTOR_ALIGNMENT).put((float) value.x).put((float) value.y).put((float) value.z);
    }

    public Std140Writer put(Matrix4fc value) {
        this.align(VECTOR_ALIGNMENT);
        value.get(this.position, this.out);
        this.position += 16 * Float.BYTES;
        return this;
    }

    /** Goes where a struct, an array or the end of the buffer may be. */
    public Std140Writer alignToStruct() {
        return this.align(VECTOR_ALIGNMENT);
    }

    /** How many bytes it has come past. */
    public int position() {
        return this.position;
    }

    private Std140Writer align(int alignment) {
        this.position = (this.position + alignment - 1) & -alignment;
        return this;
    }
}
