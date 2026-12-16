package com.synsenetwork.sunflower.client.mixin.blaze3d.vertex;

import com.mojang.blaze3d.vertex.BufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
    @Accessor("vertices")
    int sunflower$vertexCount();
}
