package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.vk.DescriptorSets;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

import java.util.List;

/** The first bindings of every pass that traces rays, declared in {@code frame.slang} and {@code tracing.slang}. */
record SceneBindings(FrameUniforms uniforms, TlasBuilder tlas, TextureTable textures) {
    /** Where a pass's own bindings start. */
    static final int COUNT = 4;

    List<Binding> layout() {
        return List.of(
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.array(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, this.textures.capacity()));
    }

    /** Needed every frame because the TLAS, its records and all textures may have been recreated. */
    void write(DescriptorSets descriptors, int frame) {
        descriptors.buffer(frame, 0, this.uniforms.buffer(frame));
        descriptors.accelerationStructure(frame, 1, this.tlas.structure(frame));
        descriptors.buffer(frame, 2, this.tlas.records(frame));
        this.textures.write(descriptors, frame, 3);
    }
}
