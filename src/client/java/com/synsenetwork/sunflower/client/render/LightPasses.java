package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.hand.HandLayerPass;
import com.synsenetwork.sunflower.client.render.lighting.FrameDenoisers;

import java.util.EnumMap;
import java.util.Map;

/**
 * Finds the surfaces on screen, all light on them and in the air before them, and adds it up to {@link
 * FrameTargets#sceneLight}. This is the order of the passes; {@link Shader} says what each of them does.
 */
public final class LightPasses implements AutoCloseable {
    public final FrameDenoisers denoisers;
    private final FrameTargets targets;
    private final ModSky modSky;
    private final HandLayerPass hands;
    private final Map<Shader, ScreenPass> screen = new EnumMap<>(Shader.class);
    private final CompositePass composite;

    /** @param hands gather their light alongside the world's */
    LightPasses(Gpu gpu, SceneBindings bindings, FrameTargets targets, ModSky modSky, HandLayerPass hands) {
        this.denoisers = new FrameDenoisers(gpu);
        this.targets = targets;
        this.modSky = modSky;
        this.hands = hands;
        for (Shader shader : Shader.values()) {
            this.screen.put(shader, new ScreenPass(gpu, bindings, shader));
        }
        this.composite = new CompositePass(gpu, bindings);
    }

    /** Draws the triangles of the BLASes in place of everything else, see {@link DebugView#WIREFRAME}. */
    void recordWireframe(GpuCommands commands) {
        this.run(commands, Shader.WIREFRAME);
    }

    /** @param debugView what the player has chosen, of which {@code view} only has those that show a buffer */
    void record(GpuCommands commands, FrameView view, DebugView debugView) {
        this.recordSurfaces(commands, view);
        this.recordLight(commands, view);

        Map<Target, SunflowerImage> smooth = Map.of();
        if (debugView.showsNoisyLight()) {
            // It reads the light as it was traced. Do not reproject across the skipped frames.
            this.denoisers.resetHistory();
        } else {
            this.denoisers.record(commands, view, this.targets);
            commands.barriers.computeToCompute();
            smooth = this.denoisers.outputs(view);
        }

        this.recordTranslucency(commands, view, smooth);
        this.composite.record(commands, this.targets, smooth, this.modSky.view());
        if (view.needsGuides()) {
            // Its debug view goes over that of the composite.
            commands.barriers.computeToCompute();
            this.run(commands, Shader.RECONSTRUCTION_GUIDES);
        }
    }

    private void run(GpuCommands commands, Shader shader) {
        this.screen.get(shader).record(commands, this.targets);
    }

    /** Traces the camera rays, and everything that only needs those. */
    private void recordSurfaces(GpuCommands commands, FrameView view) {
        this.run(commands, view.rainPuddles() ? Shader.GBUFFER : Shader.GBUFFER_DRY);
        commands.barriers.computeToCompute();

        // These don't depend on each other, so the GPU may overlap them.
        if (view.denoisesDiffuse() || view.denoisesSpecular()) {
            this.run(commands, Shader.HISTORY_TOLERANCE);
        }
        this.run(commands, Shader.SUN_SHADOW);
        // Read the G-buffer's water hit before translucency replaces it with the light of the layers.
        if (view.layerLight()) {
            this.run(commands, Shader.LAYER_LIGHT);
        }
        if (view.airGrid()) {
            this.run(commands, Shader.AIR_REACH);
        }
        if (view.emissiveLights()) {
            this.run(commands, Shader.RESTIR_DI_TEMPORAL);
            commands.barriers.computeToCompute();
            this.run(commands, Shader.RESTIR_DI_SPATIAL);
        }
        commands.barriers.computeToCompute();
    }

    /** Traces all light that builds on what {@link #recordSurfaces} has found. */
    private void recordLight(GpuCommands commands, FrameView view) {
        // Nor do these depend on each other.
        if (view.waterCaustics()) {
            this.run(commands, Shader.SUN_SHADOW_IN_WATER);
        }
        if (view.airGrid()) {
            this.run(commands, Shader.AIR_LIGHT);
        }
        if (view.mirrorLight()) {
            this.run(commands, Shader.MIRROR_LIGHT);
        }
        if (view.clouds()) {
            this.run(commands, Shader.CAMERA_CLOUDS);
        }
        this.hands.recordLight(commands);
        if (view.restirPt()) {
            this.run(commands, Shader.RESTIR_PT_INITIAL);
        } else if (view.diffuseLight()) {
            for (int path = 0; path < view.lightPaths(); path++) {
                if (path > 0) {
                    commands.barriers.computeToCompute();
                }
                this.screen.get(Shader.GI_DIFFUSE).recordPath(commands, this.targets, path);
            }
        }
        if (view.specularLight()) {
            this.run(commands, Shader.GI_SPECULAR);
        }
        commands.barriers.computeToCompute();

        if (view.restirPt()) {
            this.run(commands, Shader.RESTIR_PT_TEMPORAL);
            commands.barriers.computeToCompute();
            this.run(commands, Shader.RESTIR_PT_SPATIAL);
            commands.barriers.computeToCompute();
        }
        if (view.lightChanges()) {
            this.run(commands, Shader.LIGHT_CHANGE);
            commands.barriers.computeToCompute();
            this.run(commands, Shader.LIGHT_CONFIDENCE);
        }
        commands.barriers.computeToCompute();
    }

    /**
     * Finds what is in front of the surfaces. Comes after the denoisers, as water and glass reflect the {@code smooth}
     * light of what is in the picture.
     */
    private void recordTranslucency(GpuCommands commands, FrameView view, Map<Target, SunflowerImage> smooth) {
        this.screen.get(Shader.TRANSLUCENCY).record(commands, this.targets, smooth);
        commands.barriers.computeToCompute();

        if (view.volumetrics()) {
            this.run(commands, Shader.VOLUMETRIC);
            commands.barriers.computeToCompute();
        }
    }

    @Override
    public void close() {
        this.denoisers.close();
        this.screen.values().forEach(ScreenPass::close);
        this.composite.close();
    }
}
