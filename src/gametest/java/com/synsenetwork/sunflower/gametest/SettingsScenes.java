package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import dev.isxander.yacl3.api.ButtonOption;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.gui.YACLScreen;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

final class SettingsScenes extends SceneGroup {
    SettingsScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void settings() {
        this.context.getInput().pressKey(InputConstants.KEY_F9);
        this.context.waitTicks(6);
        this.screenshot("settings_general");
        var menu = this.context.computeOnClient(client -> (YACLScreen) client.gui.screen());
        if (menu == null || menu.config.categories().size() != 7) {
            throw new AssertionError("F9 did not open the seven settings tabs");
        }
        this.context.runOnClient(client -> menu.tabNavigationBar.selectTab(1, false));
        this.context.waitTicks(4);
        this.screenshot("settings_performance");
        var config = SunflowerConfig.HANDLER.instance();
        this.context.runOnClient(client -> {
            var action = (ButtonOption) menu.config.categories().get(1).groups().stream()
                    .flatMap(group -> group.options().stream()).filter(ButtonOption.class::isInstance)
                    .findFirst().orElseThrow();
            action.action().accept(menu, action);
            var report = SunflowerRenderer.instance().deviceReport().shareable();
            if (!report.contains("Vulkan: ") || !report.contains("NRD: ") || !report.contains("Trace to display")
                    || !report.contains("Frame generation support") || report.contains(System.getProperty("user.home"))) {
                throw new AssertionError("Incomplete or unsanitized report");
            }
            org.slf4j.LoggerFactory.getLogger("sunflower-gametest").info("Device report\n{}", report);
        });
        this.context.waitTicks(4);
        this.screenshot("settings_device");
        this.context.runOnClient(client -> {
            client.gui.screen().onClose();
            var renderer = SunflowerRenderer.instance();
            if (renderer.upscaler().whyNot(UpscalerKind.DLSS) != null) {
                this.option(menu, "upscaler", UpscalerKind.class).requestSet(UpscalerKind.DLSS);
                this.option(menu, "upscaling", UpscalingMode.class).requestSet(UpscalingMode.PERFORMANCE);
            }
        });
        this.context.waitTicks(10);
        this.context.runOnClient(client -> {
            if (config.upscaling == UpscalingMode.PERFORMANCE && config.upscaler == UpscalerKind.DLSS) {
                var renderer = SunflowerRenderer.instance();
                var report = renderer.deviceReport().shareable();
                if (renderer.currentFrame().upscaler() != null || !report.contains("Native fallback")
                        || !this.option(menu, "taa", Boolean.class).available()) {
                    throw new AssertionError("Unsupported DLSS was not reported as native fallback");
                }
            }
            menu.undo();
        });
        boolean bloom = config.bloom;
        float strength = config.bloomStrength;
        String name = "Test-" + UUID.randomUUID().toString().substring(0, 12);
        var file = FabricLoader.getInstance().getConfigDir().resolve("sunflower/profiles/profile-" + name + ".json");
        try {
            this.context.runOnClient(client -> {
                this.option(menu, "bloom", Boolean.class).requestSet(true);
                this.option(menu, "bloom_strength", Float.class).requestSet(0.25f);
                this.option(menu, "bloom", Boolean.class).requestSet(false);
                if (this.option(menu, "bloom_strength", Float.class).available() || config.bloomStrength != 0.25f) {
                    throw new AssertionError("A disabled slider lost its pending value");
                }
                this.manageProfiles(menu, name);
                this.click(client.gui.screen(), "save");
            });
            this.context.waitTicks(4);
            this.screenshot("settings_profiles");
            this.context.runOnClient(client -> {
                client.gui.screen().onClose();
                this.option(menu, "bloom", Boolean.class).requestSet(true);
                this.option(menu, "bloom_strength", Float.class).requestSet(0.1f);
                this.manageProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() != menu || config.bloom || config.bloomStrength != 0.25f) {
                    throw new AssertionError("Named profile did not round-trip");
                }
                menu.undo();
                if (config.bloom != bloom || config.bloomStrength != strength) {
                    throw new AssertionError("Undo did not restore settings");
                }
            });
            Files.writeString(file, """
                    {"format":"sunflower-1","settings":{"bloom":false,"bloom_strength":100}}
                    """);
            this.context.runOnClient(client -> {
                this.manageProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() == menu || config.bloom != bloom || config.bloomStrength != strength) {
                    throw new AssertionError("Invalid profile was applied");
                }
                client.gui.screen().onClose();
                menu.onClose();
            });
        } catch (IOException e) {
            throw new AssertionError(e);
        } finally {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T> Option<T> option(YACLScreen menu, String key, Class<T> type) {
        var option = menu.config.categories().stream().flatMap(category -> category.groups().stream())
                .flatMap(group -> group.options().stream())
                .filter(o -> o.name().getString().equals(Component.translatable("sunflower.config." + key).getString()))
                .findFirst().orElseThrow();
        type.cast(option.pendingValue());
        return (Option<T>) option;
    }

    private void manageProfiles(YACLScreen menu, String name) {
        var action = (ButtonOption) menu.config.categories().getFirst().groups().stream()
                .flatMap(group -> group.options().stream())
                .filter(ButtonOption.class::isInstance).findFirst().orElseThrow();
        action.action().accept(menu, action);
        var screen = net.minecraft.client.Minecraft.getInstance().gui.screen();
        screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .findFirst().orElseThrow().setValue(name);
    }

    private void click(Screen screen, String action) {
        String label = Component.translatable("sunflower.profiles." + action).getString();
        screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label))
                .findFirst().orElseThrow().onPress(null);
    }
}
