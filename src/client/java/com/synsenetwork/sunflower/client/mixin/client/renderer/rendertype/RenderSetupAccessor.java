package com.synsenetwork.sunflower.client.mixin.client.renderer.rendertype;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    @Accessor("useLightmap")
    boolean sunflower$useLightmap();

    @Accessor("textureTransform")
    TextureTransform sunflower$textureTransform();

    /** The values are all {@link TextureBindingAccessor}s; their own class is out of reach. */
    @Accessor("textures")
    Map<String, ?> sunflower$textures();
}
