package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * {@code EntityLight} in {@code scene_effects.slang}: the light of something that moves, like a burning mob.
 *
 * @param position in the world, or relative to the camera for the shader
 * @param radius   half the side of a cube that holds everything which belongs to the light's owner
 * @param radiance as that of blocks in {@code BlockEmitters}
 * @param range    in blocks
 */
public record EntityLight(Vec3 position, float radius, Vector3fc radiance, float range) implements ShaderStruct {
    public static final int SIZE_BYTES = 32;
    /** In a slot without a light. */
    static final EntityLight NONE = new EntityLight(Vec3.ZERO, 0, new Vector3f(), 0);

    public EntityLight relativeTo(Vec3 camera) {
        return new EntityLight(this.position.subtract(camera), this.radius, this.radiance, this.range);
    }

    @Override
    public void write(Std140Writer out) {
        out.put(this.position).put(this.radius).put(this.radiance).put(this.range);
    }
}
