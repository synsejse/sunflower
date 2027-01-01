package com.synsenetwork.sunflower.client.render;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.render.environment.Caustics;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.environment.NoiseTexture;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.frame.EffectUniforms;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import org.jspecify.annotations.Nullable;

/**
 * Descriptor set 0 of all passes, declared in {@code frame.slang}, {@code ray_traversal.slang},
 * {@code light_grid.slang}, {@code noise_texture.slang}, {@code water_glass.slang}, {@code gbuffer_surface.slang},
 * {@code scene_effects.slang}, {@code atmosphere.slang}, {@code wakes.slang} and {@code end_mirrors.slang}. It outlives
 * the pipelines, which reloading the shaders replaces.
 */
public final class SceneBindings implements AutoCloseable {
    // The places in the set, in the order of the constructor.
    private static final int FRAME = 0;
    private static final int SCENE = 1;
    private static final int GEOMETRY_RECORDS = 2;
    private static final int TEXTURES = 3;
    private static final int LIGHT_GRID = 4;
    private static final int NOISE = 5;
    private static final int WAVES = 6;
    private static final int REFRACTION = 7;
    private static final int EFFECTS = 8;
    private static final int SKY_PALETTE = 9;
    private static final int CAUSTICS = 10;
    private static final int WAKES = 11;
    private static final int MOD_SKY = 12;
    private static final int END_BEAMS = 13;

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
    private final EffectUniforms effects;
    private final ModSky modSky;
    /** Written anew each frame by {@code sky_palette_pass.slang}. Frames run one after the other, so one has to do. */
    final SunflowerBuffer skyPalette;
    /** The same by {@code end_beams_pass.slang}, for mirrors in the End. */
    final SunflowerImage endBeams;
    public final DescriptorSets descriptors;

    SceneBindings(Gpu gpu, FrameUniforms uniforms, TlasBuilder tlas, TextureTable textures,
                  LightGrid lights, NoiseTexture noise, NoiseTexture waves, Caustics caustics, Wakes wakes,
                  EffectUniforms effects, ModSky modSky) {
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
        this.descriptors = new DescriptorSets(gpu,
                Binding.UNIFORMS,
                Binding.ACCELERATION_STRUCTURE,
                Binding.BUFFER,
                Binding.textures(textures.capacity()),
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
            this.descriptors.buffer(FRAME, this.uniforms.buffer());
            this.noise.write(this.descriptors, NOISE);
            this.waves.write(this.descriptors, WAVES);
            this.descriptors.buffer(EFFECTS, this.effects.buffer());
            this.descriptors.buffer(SKY_PALETTE, this.skyPalette);
            this.caustics.write(this.descriptors, CAUSTICS);
            this.wakes.write(this.descriptors, WAKES);
            this.noise.write(this.descriptors, MOD_SKY);
            this.descriptors.image(END_BEAMS, this.endBeams.view);
        }

        // TlasBuilder replaces the structure and the records together.
        if (slot.records != this.tlas.records()) {
            slot.records = this.tlas.records();
            this.descriptors.accelerationStructure(SCENE, this.tlas.structure());
            this.descriptors.buffer(GEOMETRY_RECORDS, slot.records);
        }
        if (slot.grid != this.lights.buffer()) {
            slot.grid = this.lights.buffer();
            this.descriptors.buffer(LIGHT_GRID, slot.grid);
        }
        if (slot.refraction != targets.image(Target.REFRACTION)) {
            slot.refraction = targets.image(Target.REFRACTION);
            this.descriptors.image(REFRACTION, slot.refraction.view);
        }
        if (slot.modSky != this.modSky.aroundCamera()) {
            slot.modSky = this.modSky.aroundCamera();
            if (slot.modSky != null) {
                this.descriptors.image(MOD_SKY, ImageView.of(slot.modSky));
            } else {
                // No shader reads it then, but it has to be an image that exists.
                this.noise.write(this.descriptors, MOD_SKY);
            }
        }
        if (slot.textureRevision != this.textures.revision()) {
            this.textures.write(this.descriptors, TEXTURES);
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
