package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.scene.WavingQuads;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SectionCompiler.Results.class)
public abstract class SectionCompilerResultsMixin implements WavingQuads {
    @Unique
    private final int[] sunflower$wavingQuads = new int[ChunkSectionLayer.values().length];

    @Override
    public int sunflower$wavingQuads(ChunkSectionLayer layer) {
        return this.sunflower$wavingQuads[layer.ordinal()];
    }

    @Override
    public void sunflower$setWavingQuads(ChunkSectionLayer layer, int count) {
        this.sunflower$wavingQuads[layer.ordinal()] = count;
    }
}
