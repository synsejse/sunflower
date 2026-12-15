package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.vk.DepthWriter;
import com.synsenetwork.sunflower.client.vk.VkContext;

import java.util.EnumMap;
import java.util.Map;

/** One generation of pipelines. Reloading the shaders replaces all of them or none. */
record RenderPasses(Map<Shader, ScreenPass> screen, CompositePass composite, PostProcessPass post,
                    DepthWriter depthWriter) implements AutoCloseable {

    /** @throws RuntimeException if any shader fails to load, with everything created before it closed again */
    static RenderPasses create(VkContext ctx, SceneBindings scene) {
        Map<Shader, ScreenPass> screen = new EnumMap<>(Shader.class);
        CompositePass composite = null;
        PostProcessPass post = null;
        try {
            for (Shader shader : Shader.values()) {
                screen.put(shader, new ScreenPass(ctx, scene, shader));
            }
            composite = new CompositePass(ctx, scene);
            post = new PostProcessPass(ctx, scene);
            return new RenderPasses(screen, composite, post, new DepthWriter(ctx));
        } catch (RuntimeException e) {
            screen.values().forEach(ScreenPass::close);
            if (composite != null) {
                composite.close();
            }
            if (post != null) {
                post.close();
            }
            throw e;
        }
    }

    @Override
    public void close() {
        this.screen.values().forEach(ScreenPass::close);
        this.composite.close();
        this.post.close();
        this.depthWriter.close();
    }
}
