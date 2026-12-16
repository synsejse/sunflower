package com.synsenetwork.sunflower.client.mixin.client;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {
    @Accessor("accumulatedDX")
    double sunflower$accumulatedDX();

    @Accessor("accumulatedDY")
    double sunflower$accumulatedDY();

    @Accessor("ignoreFirstMove")
    boolean sunflower$ignoreFirstMove();
}
