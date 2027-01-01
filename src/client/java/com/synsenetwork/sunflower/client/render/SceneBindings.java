package com.synsenetwork.sunflower.client.render;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.render.environment.Caustics;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.environment.NoiseTexture;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.render.frame.SceneEffects;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

/**
 * Descriptor set 0 of all passes, declared in {@code frame.slang}, {@code ray_traversal.slang},
 * {@code light_grid.slang}, {@code noise_texture.slang}, {@code water_glass.slang}, {@code gbuffer_surface.slang},
 * {@code scene_effects.slang}, {@code atmosphere.slang}, {@code wakes.slang} and {@code end_mirrors.slang}. It outlives
 * the pipelines, which reloading the shaders replaces.
 */
public final class SceneBindings implements AutoCloseable {
    /** Of {@code SkyPalette} in {@code atmosphere.slang}. */
    private static final int SKY_PALETTE_BYTES = 256;
    /** Of {@code end_mirrors.slang}: how wide a side of the cube is, of which three lie side by side in two rows. */
    private static final int BEAMS_SIDE_PIXELS = 128;

    /** What a slot's set points to, so that only what is another object than last time is written again. */
    private static final class Bound {
        SunflowerBuffer records;
        SunflowerBuffer grid;
        SunflowerImage refraction;
        @Nullable GpuTextureView modSky;
        long textureRevision;
    }

    private final Gpu gpu;
    private final Bound[] bound = new Bound[Gpu.FRAMES_IN_FLIGHT];
    private final FrameUniforms uniforms;
    private final TlasBuilder tlas;
    private final TextureTable textures;
    private final LightGrid lights;
    private final NoiseTexture noise;
    private final NoiseTexture waves;
    private final Caustics caustics;
    private final Wakes wakes;
    private final SceneEffects effects;
    private final ModSky modSky;
    /** Written anew each frame by {@code sky_palette_pass.slang}. Frames run one after the other, so one has to do. */
    final SunflowerBuffer skyPalette;
    /** The same by {@code end_beams_pass.slang}, for mirrors in the End. */
    final SunflowerImage endBeams;
    public final DescriptorSets descriptors;

    SceneBindings(Gpu gpu, FrameUniforms uniforms, TlasBuilder tlas, TextureTable textures,
                  LightGrid lights, NoiseTexture noise, NoiseTexture waves, Caustics caustics, Wakes wakes,
                  SceneEffects effects, ModSky modSky) {
        this.gpu = gpu;
        this.uniforms = uniforms;
        this.tlas = tlas;
        this.textures = textures;
        this.lights = lights;
        this.noise = noise;
        this.waves = waves;
        this.caustics = caustics;
        this.wakes = wakes;
        this.effects = effects;
        this.modSky = modSky;
        this.skyPalette = SunflowerBuffer.deviceLocal(gpu, "sky palette", SKY_PALETTE_BYTES,
                BufferUse.STORAGE, BufferUse.UNIFORMS);
        this.endBeams = new SunflowerImage(gpu, "End beams", PixelFormat.R11G11B10F,
                3 * BEAMS_SIDE_PIXELS, 2 * BEAMS_SIDE_PIXELS, ImageUse.OUTPUT);
        this.descriptors = new DescriptorSets(gpu, VK12.VK_SHADER_STAGE_COMPUTE_BIT,
                Binding.UNIFORMS,
                Binding.single(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
                Binding.BUFFER,
                Binding.array(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, textures.capacity()),
                Binding.BUFFER,
                Binding.SAMPLED,
                Binding.SAMPLED,
                Binding.IMAGE,
                Binding.UNIFORMS,
                Binding.UNIFORMS,
                Binding.SAMPLED,
                Binding.SAMPLED,
                Binding.SAMPLED,
                Binding.SAMPLED);
    }

    /** Only the idle slot may be updated. Object identity also catches recycled Vulkan handles. */
    void write(FrameTargets targets) {
        Bound slot = this.bound[this.gpu.frameSlot()];
        if (slot == null) {
            slot = new Bound();
            this.bound[this.gpu.frameSlot()] = slot;
            this.descriptors.buffer(0, this.uniforms.buffer());
            this.noise.write(this.descriptors, 5);
            this.waves.write(this.descriptors, 6);
            this.descriptors.buffer(8, this.effects.buffer());
            this.descriptors.buffer(9, this.skyPalette);
            this.caustics.write(this.descriptors, 10);
            this.wakes.write(this.descriptors, 11);
            this.noise.write(this.descriptors, 12);
            this.descriptors.image(13, this.endBeams.view, this.gpu.linearSampler);
        }

        // TlasBuilder.grow replaces the structure and records together.
        if (slot.records != this.tlas.records()) {
            slot.records = this.tlas.records();
            this.descriptors.accelerationStructure(1, this.tlas.structure());
            this.descriptors.buffer(2, slot.records);
        }
        if (slot.grid != this.lights.buffer()) {
            slot.grid = this.lights.buffer();
            this.descriptors.buffer(4, slot.grid);
        }
        if (slot.refraction != targets.image(Target.REFRACTION)) {
            slot.refraction = targets.image(Target.REFRACTION);
            this.descriptors.image(7, slot.refraction.view, 0);
        }
        if (slot.modSky != this.modSky.aroundCamera()) {
            slot.modSky = this.modSky.aroundCamera();
            if (slot.modSky != null) {
                this.descriptors.image(12, ImageView.of(slot.modSky), this.gpu.linearSampler);
            } else {
                // No shader reads it then, but it has to be an image that exists.
                this.noise.write(this.descriptors, 12);
            }
        }
        if (slot.textureRevision != this.textures.revision()) {
            this.textures.write(this.descriptors, 3);
            slot.textureRevision = this.textures.revision();
        }
    }

    @Override
    public void close() {
        this.descriptors.close();
        this.skyPalette.close();
        this.endBeams.close();
    }
}
