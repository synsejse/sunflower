package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import org.joml.Matrix4fc;

/**
 * {@code WarpSettings} in {@code frame_warp_pass.slang}.
 *
 * @param turnedToTraced   from the picture that the display shows to the one that was traced
 * @param turnedToPrevious to the last picture, including the way that the camera has moved since
 * @param hasPrevious      whether there is a last picture
 */
public record WarpSettings(Matrix4fc turnedToTraced, Matrix4fc tracedToTurned, Matrix4fc turnedToPrevious,
                           Matrix4fc previousToTurned, int shownWidth, int shownHeight, boolean hasPrevious)
        implements ShaderStruct {
    public static final int SIZE_BYTES = 272;

    @Override
    public void write(Std140Writer out) {
        out.put(this.turnedToTraced)
                .put(this.tracedToTurned)
                .put(this.turnedToPrevious)
                .put(this.previousToTurned)
                .put(this.shownWidth, this.shownHeight)
                .put(this.hasPrevious ? 1 : 0)
                .alignToStruct();
    }
}
