package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import org.joml.Matrix4fc;

/**
 * {@code ShownViews} in {@code generation_world_pass.slang}: from the picture that the display shows to the one that
 * was traced, each pair from the same eye.
 *
 * @param previousTracedToShown of the frame before
 */
public record ShownViews(Matrix4fc shownToTraced, Matrix4fc tracedToShown, Matrix4fc previousTracedToShown,
                         int shownWidth, int shownHeight) implements ShaderStruct {
    public static final int SIZE_BYTES = 208;

    @Override
    public void write(Std140Writer out) {
        out.put(this.shownToTraced)
                .put(this.tracedToShown)
                .put(this.previousTracedToShown)
                .put(this.shownWidth, this.shownHeight)
                .alignToStruct();
    }
}
