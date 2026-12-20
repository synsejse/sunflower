package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.synsenetwork.sunflower.client.scene.section.SectionMaterials;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Lets a section's materials travel with its vertices. */
@Mixin({SectionCompiler.Results.class, CompiledSectionMesh.class})
public abstract class SectionMaterialsHolderMixin implements SectionMaterials.Holder {
    @Unique
    private @Nullable SectionMaterials sunflower$materials;

    @Override
    public @Nullable SectionMaterials sunflower$takeMaterials() {
        SectionMaterials materials = this.sunflower$materials;
        this.sunflower$materials = null;
        return materials;
    }

    @Override
    public void sunflower$setMaterials(@Nullable SectionMaterials materials) {
        this.sunflower$materials = materials;
    }
}
