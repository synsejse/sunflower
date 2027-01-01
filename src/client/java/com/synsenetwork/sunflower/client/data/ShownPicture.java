package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code ShownPicture} in {@code picture_pass.slang}.
 *
 * @param isMapped whether the colors are ready for the display
 */
public record ShownPicture(OutputSettings output, int displayWidth, int displayHeight, int pictureWidth,
                           int pictureHeight, boolean isMapped) implements ShaderStruct {
    public static final int SIZE_BYTES = OutputSettings.SIZE_BYTES + 20;

    @Override
    public void write(Std140Writer out) {
        this.output.write(out);
        out.put(this.displayWidth, this.displayHeight)
                .put(this.pictureWidth, this.pictureHeight)
                .put(this.isMapped ? 1 : 0);
    }
}
