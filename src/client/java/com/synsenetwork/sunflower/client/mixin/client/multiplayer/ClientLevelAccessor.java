package com.synsenetwork.sunflower.client.mixin.client.multiplayer;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
    /** For how many more ticks lightning lights up the sky. */
    @Accessor("skyFlashTime")
    int sunflower$skyFlashTime();
}
