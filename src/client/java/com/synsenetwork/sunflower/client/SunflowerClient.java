package com.synsenetwork.sunflower.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.ProblemNotices;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.SunflowerConfigScreen;
import com.synsenetwork.sunflower.client.loading.ShaderPreparation;
import com.synsenetwork.sunflower.client.natives.BundledNatives;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.resource.v1.reloader.ResourceReloaderKeys;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackType;

public final class SunflowerClient implements ClientModInitializer {
    private final ShaderPreparation shaderPreparation = new ShaderPreparation();
    private KeyMapping settingsKey;
    private KeyMapping toggleKey;
    private KeyMapping frameWarpKey;
    private KeyMapping reloadShadersKey;
    private final ProblemNotices problems = new ProblemNotices();

    @Override
    public void onInitializeClient() {
        SunflowerConfig.HANDLER.load();
        new BundledNatives(FabricLoader.getInstance()).unpack();

        KeyMapping.Category keyCategory = KeyMapping.Category.register(Sunflower.id("keys"));
        this.settingsKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.sunflower.settings", InputConstants.KEY_F9, keyCategory));
        this.toggleKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.sunflower.toggle", InputConstants.KEY_F7, keyCategory));
        this.frameWarpKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.sunflower.toggle_frame_warp", InputConstants.KEY_F8, keyCategory));
        this.reloadShadersKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.sunflower.reload_shaders", InputConstants.KEY_F10, keyCategory));

        // The line under the loading screen's bar is written in vanilla's font and language.
        ResourceLoader resources = ResourceLoader.get(PackType.CLIENT_RESOURCES);
        resources.registerReloadListener(ShaderPreparation.ID, this.shaderPreparation);
        resources.addListenerOrdering(ResourceReloaderKeys.Client.FONTS, ShaderPreparation.ID);
        resources.addListenerOrdering(ResourceReloaderKeys.Client.LANGUAGES, ShaderPreparation.ID);

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> SunflowerRenderer.start(this.shaderPreparation));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> SunflowerRenderer.stop());
        ClientTickEvents.END_CLIENT_TICK.register(this::handleKeys);

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            if (renderer != null) {
                renderer.distantTerrain().load(level, chunk.getPos());
            }
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            if (renderer != null) {
                renderer.distantTerrain().unload(level, chunk);
            }
        });

        // Vanilla keeps terrain buffers alive until the next world; disconnect may fire off the render thread.
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            if (renderer != null) {
                renderer.releaseScene();
            }
        }));

        // Portals swap the level without a disconnect.
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            if (renderer != null) {
                renderer.resetHistory();
            }
        });

        LevelRenderEvents.BEFORE_RENDER_PASS.register(context -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            if (renderer != null) {
                renderer.render(context.gameRenderer().mainRenderTarget(), context.levelState(),
                        (ModSky.Source) context.levelRenderer());
            }
        });
    }

    private void handleKeys(Minecraft client) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        while (this.settingsKey.consumeClick()) {
            if (client.gui.screen() == null) {
                client.gui.setScreen(SunflowerConfigScreen.create(null));
            }
        }

        while (this.toggleKey.consumeClick()) {
            renderer.toggle(client);
            String key = renderer.isEnabled() ? "sunflower.enabled" : "sunflower.disabled";
            client.gui.hud.setOverlayMessage(Component.translatable(key), false);
        }

        while (this.frameWarpKey.consumeClick()) {
            String key = renderer.toggleFrameWarp() ? "sunflower.frame_warp.on" : "sunflower.frame_warp.off";
            client.gui.hud.setOverlayMessage(Component.translatable(key), false);
        }

        while (this.reloadShadersKey.consumeClick()) {
            renderer.reloadShaders(success -> {
                String key = success ? "sunflower.reloaded" : "sunflower.reload_failed";
                client.gui.hud.setOverlayMessage(Component.translatable(key), false);
            });
        }
        renderer.pollShaderReload();
        this.problems.tick(client, renderer);
    }
}
