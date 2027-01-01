package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;

/**
 * {@code WavingUpdate} in {@code waving_update_pass.slang}: which vertices to move, by their addresses.
 *
 * @param origin        the section's corner, relative to the camera
 * @param source        vanilla's vertices, where they are without wind
 * @param lastPositions where {@code target} had them in the last frame
 * @param stretches     {@link Stretch}es of whoever walks through the section
 * @param starts        whether there was no last frame
 * @param bendResponse  how far a plant moves toward its target this frame, from 0 to 1
 */
public record WavingUpdate(FoliageWind wind, Vec3 origin, int vertexCount, long source, long target,
                           long lastPositions, long stretches, int stretchCount, boolean starts, float bendResponse)
        implements ShaderStruct {
    public static final int SIZE_BYTES = FoliageWind.SIZE_BYTES + 60;

    @Override
    public void write(Std140Writer out) {
        this.wind.write(out);
        out.put(this.origin)
                .put(this.vertexCount)
                .put(this.source)
                .put(this.target)
                .put(this.lastPositions)
                .put(this.stretches)
                .put(this.stretchCount)
                .put(this.starts ? 1 : 0)
                .put(this.bendResponse);
    }
}
