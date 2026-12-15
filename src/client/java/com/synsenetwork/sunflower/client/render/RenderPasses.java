package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.scene.WavingFoliage;
import com.synsenetwork.sunflower.client.vk.AddressComputePipeline;
import com.synsenetwork.sunflower.client.vk.DepthWriter;
import com.synsenetwork.sunflower.client.vk.VkContext;

import java.util.EnumMap;
import java.util.Map;

/** One generation of pipelines. Reloading the shaders replaces all of them or none. */
record RenderPasses(Map<Shader, ScreenPass> screen, CompositePass composite, DepthWriter depthWriter,
                    AddressComputePipeline wavingUpdate) implements AutoCloseable {

    /** @throws RuntimeException if any shader fails to load, with everything created before it closed again */
    static RenderPasses create(VkContext ctx, SceneBindings scene) {
        Map<Shader, ScreenPass> screen = new EnumMap<>(Shader.class);
        CompositePass composite = null;
        AddressComputePipeline wavingUpdate = null;
        try {
            wavingUpdate = new AddressComputePipeline(ctx, WavingFoliage.SHADER, WavingFoliage.PUSH_CONSTANT_BYTES);
            for (Shader shader : Shader.values()) {
                screen.put(shader, new ScreenPass(ctx, scene, shader));
            }
            composite = new CompositePass(ctx, scene);
            return new RenderPasses(screen, composite, new DepthWriter(ctx), wavingUpdate);
        } catch (RuntimeException e) {
            screen.values().forEach(ScreenPass::close);
            if (composite != null) {
                composite.close();
            }
            if (wavingUpdate != null) {
                wavingUpdate.close();
            }
            throw e;
        }
    }

    @Override
    public void close() {
        this.screen.values().forEach(ScreenPass::close);
        this.composite.close();
        this.depthWriter.close();
        this.wavingUpdate.close();
    }
}
