package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import net.minecraft.client.renderer.state.level.LevelRenderState;

/**
 * What belongs to the world without a ray ever hitting it: rain and snow, the sky that mods draw, and the waves on
 * water with the light that they bundle. Render thread only.
 */
public final class Environment implements AutoCloseable {
    public final NoiseTexture noise;
    public final NoiseTexture waves;
    public final Caustics caustics;
    public final Wakes wakes;
    public final ModSky modSky = new ModSky();
    public final WeatherColumns weather;

    public Environment(Gpu gpu, TextureTable textures) {
        this.noise = new NoiseTexture(gpu, NoiseTexture.NOISE);
        this.waves = new NoiseTexture(gpu, NoiseTexture.WAVES);
        this.caustics = new Caustics(gpu, this.waves);
        this.wakes = new Wakes(gpu);
        this.weather = new WeatherColumns(gpu, textures);
    }

    /** Before the frame's uniforms are written, which tell shaders about it. */
    public void beginFrame(LevelRenderState state) {
        this.weather.write(state);
        this.wakes.beginFrame(state);
        this.modSky.beginFrame(state);
    }

    @Override
    public void close() {
        this.weather.close();
        this.modSky.close();
        this.caustics.close();
        this.wakes.close();
        this.noise.close();
        this.waves.close();
    }
}
