package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.warp.CameraTurn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * What an HDR display gets. {@code RT_HDR=1 scripts/headless.sh} runs the game on one, as far as Vulkan can tell;
 * without it the setting changes nothing.
 */
final class HdrScenes extends SceneGroup {
    private static final boolean HAS_HDR_DISPLAY = "1".equals(System.getenv("RT_HDR"));

    HdrScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The picture, the frame warp and a debug view in HDR, and back in SDR without a restart. */
    void output() {
        this.configure(config -> config.hdr = true);
        String output = this.context.computeOnClient(client -> SunflowerRenderer.instance().hdr().display.status());
        if (HAS_HDR_DISPLAY && output.startsWith("SDR")) {
            throw new AssertionError("Expected HDR output, got " + output);
        }

        // The warp turns FP16 pictures, and a reload compares the pipelines that HDR compiled on first use.
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp()
                .setTestTurn(CameraTurn.NONE, new CameraTurn(2, 1)));
        this.reloadShaders();
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().clearTestTurn());

        // A debug view goes to the display like a HUD.
        this.configure(config -> config.debugView = DebugView.ROUGHNESS);
        this.configure(config -> config.debugView = DebugView.NONE);

        this.configure(config -> config.hdr = false);
        this.context.runOnClient(client -> {
            if (SunflowerRenderer.instance().hdr().display.isHdr()) {
                throw new AssertionError("Expected SDR output after disabling HDR");
            }
        });
    }
}
