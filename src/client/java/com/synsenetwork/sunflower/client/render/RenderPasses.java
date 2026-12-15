package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.vk.DepthWriter;
import com.synsenetwork.sunflower.client.vk.VkContext;

/** One generation of pipelines. Reloading the shaders replaces all of them or none. */
record RenderPasses(GbufferPass gbuffer, SunShadowPass sunShadow, CompositePass composite, DepthWriter depthWriter)
        implements AutoCloseable {

    /** @throws RuntimeException if any shader fails to load, with everything created before it closed again */
    static RenderPasses create(VkContext ctx, SceneBindings scene) {
        GbufferPass gbuffer = null;
        SunShadowPass sunShadow = null;
        CompositePass composite = null;
        try {
            gbuffer = new GbufferPass(ctx, scene);
            sunShadow = new SunShadowPass(ctx, scene);
            composite = new CompositePass(ctx, scene.uniforms());
            return new RenderPasses(gbuffer, sunShadow, composite, new DepthWriter(ctx));
        } catch (RuntimeException e) {
            if (gbuffer != null) {
                gbuffer.close();
            }
            if (sunShadow != null) {
                sunShadow.close();
            }
            if (composite != null) {
                composite.close();
            }
            throw e;
        }
    }

    @Override
    public void close() {
        this.gbuffer.close();
        this.sunShadow.close();
        this.composite.close();
        this.depthWriter.close();
    }
}
