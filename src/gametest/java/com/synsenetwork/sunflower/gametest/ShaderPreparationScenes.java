package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/**
 * The pipelines that the renderer starts with compile beside Minecraft's loading screen, which waits for them. Not a
 * {@link SceneGroup}: it looks at the title screen, before any world is open.
 */
final class ShaderPreparationScenes {
    private final ClientGameTestContext context;

    ShaderPreparationScenes(ClientGameTestContext context) {
        this.context = context;
    }

    /** The test starts once the loading screen has gone, so by then every pipeline has to be compiled. */
    void titleScreen() {
        this.context.runOnClient(client -> {
            if (SunflowerRenderer.instance().shaderPreparation().isWaiting()) {
                throw new AssertionError("The loading screen went before the shaders were compiled");
            }
        });
    }
}
