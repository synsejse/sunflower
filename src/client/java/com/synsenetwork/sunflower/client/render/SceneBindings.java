package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.environment.NoiseTexture;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.render.frame.SceneEffects;
import com.synsenetwork.sunflower.client.render.lighting.RadianceCache;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

/**
 * Descriptor set 0 of all passes, declared in {@code frame.slang}, {@code ray_traversal.slang},
 * {@code light_grid.slang}, {@code noise_texture.slang}, {@code water_glass.slang}, {@code gbuffer_surface.slang},
 * {@code scene_effects.slang}, {@code atmosphere.slang} and {@code radiance_cache.slang}. It outlives the pipelines,
 * which reloading the shaders replaces.
 */
public final class SceneBindings implements AutoCloseable {
    /** Of {@code SkyPalette} in {@code atmosphere.slang}. */
    private static final int SKY_PALETTE_BYTES = 256;

    /** What a slot's set points to, so that only what is another object than last time is written again. */
    private static final class Bound {
        SunflowerBuffer records;
        SunflowerBuffer grid;
        SunflowerImage refraction;
        long textureRevision;
    }

    private final Bound[] bound = new Bound[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private final FrameUniforms uniforms;
    private final TlasBuilder tlas;
    private final TextureTable textures;
    private final LightGrid lights;
    private final NoiseTexture noise;
    private final NoiseTexture waves;
    private final SceneEffects effects;
    private final RadianceCache radianceCache;
    /** Written anew each frame by {@code sky_palette_pass.slang}. Frames run one after the other, so one has to do. */
    final SunflowerBuffer skyPalette;
    public final DescriptorSets descriptors;

    SceneBindings(SunflowerVulkanContext ctx, FrameUniforms uniforms, TlasBuilder tlas, TextureTable textures,
                  LightGrid lights, NoiseTexture noise, NoiseTexture waves, SceneEffects effects,
                  RadianceCache radianceCache) {
        this.uniforms = uniforms;
        this.tlas = tlas;
        this.textures = textures;
        this.lights = lights;
        this.noise = noise;
        this.waves = waves;
        this.effects = effects;
        this.radianceCache = radianceCache;
        this.skyPalette = SunflowerBuffer.deviceLocal(ctx, "sky palette", SKY_PALETTE_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        this.descriptors = new DescriptorSets(ctx, VK12.VK_SHADER_STAGE_COMPUTE_BIT,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.array(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, textures.capacity()),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
    }

    /** Only the idle slot may be updated. Object identity also catches recycled Vulkan handles. */
    void write(int frame, FrameTargets targets) {
        Bound slot = this.bound[frame];
        if (slot == null) {
            slot = new Bound();
            this.bound[frame] = slot;
            this.descriptors.buffer(frame, 0, this.uniforms.buffer(frame));
            this.noise.write(this.descriptors, frame, 5);
            this.waves.write(this.descriptors, frame, 6);
            this.descriptors.buffer(frame, 8, this.effects.buffer(frame));
            this.descriptors.buffer(frame, 9, this.skyPalette);
            this.descriptors.buffer(frame, 10, this.radianceCache.entries());
            this.descriptors.buffer(frame, 11, this.radianceCache.samples());
        }

        // TlasBuilder.grow replaces the structure and records together.
        if (slot.records != this.tlas.records(frame)) {
            slot.records = this.tlas.records(frame);
            this.descriptors.accelerationStructure(frame, 1, this.tlas.structure(frame));
            this.descriptors.buffer(frame, 2, slot.records);
        }
        if (slot.grid != this.lights.buffer()) {
            slot.grid = this.lights.buffer();
            this.descriptors.buffer(frame, 4, slot.grid);
        }
        if (slot.refraction != targets.image(Target.REFRACTION)) {
            slot.refraction = targets.image(Target.REFRACTION);
            this.descriptors.image(frame, 7, slot.refraction.view, 0);
        }
        if (slot.textureRevision != this.textures.revision()) {
            this.textures.write(this.descriptors, frame, 3);
            slot.textureRevision = this.textures.revision();
        }
    }

    @Override
    public void close() {
        this.descriptors.close();
        this.skyPalette.close();
    }
}
