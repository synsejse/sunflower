package com.synsenetwork.sunflower.client.mixin.client.renderer.block;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Gives water a surface where more of it falls in. Vanilla leaves that out, as between any two blocks of water, but
 * ours is so clear that one would look into the hole through the foot of the fall.
 */
@Mixin(FluidRenderer.class)
public abstract class FluidRendererMixin {
    @WrapOperation(method = "tesselate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/FluidRenderer;isNeighborSameFluid("
                    + "Lnet/minecraft/world/level/material/FluidState;"
                    + "Lnet/minecraft/world/level/material/FluidState;)Z"))
    private boolean sunflower$endFall(FluidState fluid, FluidState above, Operation<Boolean> isSame) {
        boolean isCovered = isSame.call(fluid, above);
        if (!isCovered || !TranslucentBlock.isFallingWater(above) || TranslucentBlock.isFallingWater(fluid)) {
            return isCovered;
        }

        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || !renderer.isEnabled();
    }
}
