package com.synsenetwork.sunflower.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

public class SunflowerClient implements ClientModInitializer {
    private static final KeyMapping.Category KEYS = KeyMapping.Category.register(Sunflower.id("keys"));
    private static final KeyMapping TOGGLE = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.sunflower.toggle", InputConstants.KEY_F7, KEYS));
    private static final KeyMapping RELOAD_SHADERS = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.sunflower.reload_shaders", InputConstants.KEY_F10, KEYS));

    @Override
    public void onInitializeClient() {
        SunflowerConfig.load();

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> SunflowerRenderer.start());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> SunflowerRenderer.stop());
        ClientTickEvents.END_CLIENT_TICK.register(SunflowerClient::handleKeys);
        // Vanilla itself keeps the terrain buffers until the next world. The event may come from a network thread.
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) ->
                client.execute(SunflowerRenderer::releaseScene));
        LevelRenderEvents.BEFORE_RENDER_PASS.register(context ->
                SunflowerRenderer.render(context.gameRenderer().mainRenderTarget(), context.levelState()));
    }

    private static void handleKeys(Minecraft client) {
        while (TOGGLE.consumeClick()) {
            SunflowerRenderer.toggle(client);
            showMessage(client, SunflowerRenderer.isEnabled() ? "sunflower.enabled" : "sunflower.disabled");
        }
        while (RELOAD_SHADERS.consumeClick()) {
            showMessage(client, SunflowerRenderer.reloadShaders() ? "sunflower.reloaded" : "sunflower.reload_failed");
        }
    }

    private static void showMessage(Minecraft client, String key) {
        client.gui.hud.setOverlayMessage(Component.translatable(key), false);
    }
}
