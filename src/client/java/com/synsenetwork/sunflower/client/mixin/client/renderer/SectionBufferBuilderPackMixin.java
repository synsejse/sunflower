package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesher;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** A worker holds the pack until the section is finished, so it can also reuse the mesher's grids and face arrays. */
@Mixin(SectionBufferBuilderPack.class)
public abstract class SectionBufferBuilderPackMixin implements GreedyMesher.Holder {
    @Unique
    private @Nullable GreedyMesher sunflower$greedy;

    @Override
    public GreedyMesher sunflower$greedyMesher() {
        this.sunflower$greedy = GreedyMesher.forSection(this.sunflower$greedy);
        return this.sunflower$greedy;
    }
}
