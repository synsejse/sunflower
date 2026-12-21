package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.LightDenoiser;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** The settings screen and the screens behind its buttons, driven the way a player's clicks drive them. */
final class SettingsScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final int TAB_COUNT = 7;
    private static final int GENERAL_TAB = 0;
    private static final int PERFORMANCE_TAB = 1;
    private static final int LIGHTING_TAB = 2;
    private static final int DIAGNOSTICS_TAB = 6;
    private static final float SAVED_STRENGTH = 0.25f;

    SettingsScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** F9, its tabs, the device report, an upscaler that this device lacks, and profiles there and back. */
    void settings() {
        this.context.getInput().pressKey(InputConstants.KEY_F9);
        this.context.waitTicks(6);
        this.screenshot("settings_general");
        YACLScreen menu = this.context.computeOnClient(client -> (YACLScreen) client.gui.screen());
        if (menu == null || menu.config.categories().size() != TAB_COUNT) {
            throw new AssertionError("F9 did not open the seven settings tabs");
        }

        this.context.runOnClient(client -> menu.tabNavigationBar.selectTab(DIAGNOSTICS_TAB, false));
        this.context.waitTicks(4);
        this.screenshot("settings_diagnostics");

        this.context.runOnClient(client -> menu.tabNavigationBar.selectTab(PERFORMANCE_TAB, false));
        this.context.waitTicks(4);
        this.screenshot("settings_performance");

        this.deviceReport(menu);
        this.unsupportedUpscaler(menu);
        this.context.runOnClient(client -> menu.tabNavigationBar.selectTab(LIGHTING_TAB, false));
        this.context.waitTicks(4);
        this.screenshot("settings_lighting");
        this.profiles(menu);
    }

    private void deviceReport(YACLScreen menu) {
        this.context.runOnClient(client -> {
            ButtonOption open = this.firstButton(menu, PERFORMANCE_TAB);
            open.action().accept(menu, open);

            String report = SunflowerRenderer.instance().deviceReport().shareable();
            boolean isComplete = report.contains("Vulkan: ") && report.contains("NRD: ")
                    && report.contains("Resolution: ") && report.contains("Frame generation support");
            if (!isComplete || report.contains(System.getProperty("user.home"))) {
                throw new AssertionError("Incomplete or unsanitized report");
            }
            LOGGER.info("Device report\n{}", report);
        });
        this.context.waitTicks(4);
        this.screenshot("settings_device");
        this.context.runOnClient(client -> client.gui.screen().onClose());
    }

    /** Only where there is no DLSS, which then has to leave the picture at its native size and say so. */
    private void unsupportedUpscaler(YACLScreen menu) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.context.runOnClient(client -> {
            if (SunflowerRenderer.instance().upscaler().whyNot(UpscalerKind.DLSS) != null) {
                this.option(menu, "upscaler", UpscalerKind.class).requestSet(UpscalerKind.DLSS);
                this.option(menu, "upscaling", UpscalingMode.class).requestSet(UpscalingMode.PERFORMANCE);
            }
        });
        this.context.waitTicks(10);

        this.context.runOnClient(client -> {
            if (config.upscaling == UpscalingMode.PERFORMANCE && config.upscaler == UpscalerKind.DLSS) {
                SunflowerRenderer renderer = SunflowerRenderer.instance();
                String report = renderer.deviceReport().shareable();
                if (renderer.currentFrame().upscaler() != null || !report.contains("not running")
                        || !this.option(menu, "taa", Boolean.class).available()) {
                    throw new AssertionError("Unsupported DLSS was not reported as not running");
                }
            }
            menu.undo();
        });
    }

    /** Leaves the settings and the profile folder as they were. */
    private void profiles(YACLScreen menu) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        LightDenoiser denoiser = config.lightDenoiser;
        boolean bloom = config.bloom;
        float strength = config.bloomStrength;
        String name = "Test-" + UUID.randomUUID().toString().substring(0, 12);
        Path file = FabricLoader.getInstance().getConfigDir().resolve("sunflower/profiles/profile-" + name + ".json");

        try {
            this.context.runOnClient(client -> {
                Option<LightDenoiser> filter = this.option(menu, "light_denoiser", LightDenoiser.class);
                filter.requestSet(LightDenoiser.REBLUR);
                this.option(menu, "denoise_diffuse", Boolean.class).requestSet(false);
                this.option(menu, "denoise_specular", Boolean.class).requestSet(false);
                if (filter.available() || config.lightDenoiser != LightDenoiser.REBLUR) {
                    throw new AssertionError("Disabling both denoisers should only disable the selector");
                }
                this.option(menu, "denoise_diffuse", Boolean.class).requestSet(true);
                if (!filter.available()) {
                    throw new AssertionError("Diffuse light alone needs the denoiser selector");
                }
                this.option(menu, "denoise_specular", Boolean.class).requestSet(true);

                this.option(menu, "bloom", Boolean.class).requestSet(true);
                this.option(menu, "bloom_strength", Float.class).requestSet(SAVED_STRENGTH);
                this.option(menu, "bloom", Boolean.class).requestSet(false);
                if (this.option(menu, "bloom_strength", Float.class).available()
                        || config.bloomStrength != SAVED_STRENGTH) {
                    throw new AssertionError("A disabled slider lost its pending value");
                }

                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "save");
            });
            this.context.waitTicks(4);
            this.screenshot("settings_profiles");

            this.context.runOnClient(client -> {
                client.gui.screen().onClose();
                this.option(menu, "bloom", Boolean.class).requestSet(true);
                this.option(menu, "bloom_strength", Float.class).requestSet(0.1f);
                this.option(menu, "light_denoiser", LightDenoiser.class).requestSet(denoiser);
                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() != menu || config.bloom || config.bloomStrength != SAVED_STRENGTH
                        || config.lightDenoiser != LightDenoiser.REBLUR) {
                    throw new AssertionError("Named profile did not round-trip");
                }

                menu.undo();
                if (config.bloom != bloom || config.bloomStrength != strength || config.lightDenoiser != denoiser) {
                    throw new AssertionError("Undo did not restore settings");
                }
            });

            // A strength that no slider reaches. The profile screen has to stay open and nothing may change.
            Files.writeString(file, """
                    {"format":"sunflower-1","settings":{"bloom":false,"bloom_strength":100}}
                    """);
            this.context.runOnClient(client -> {
                this.openProfiles(menu, name);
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

    /** The one button of a tab, which opens another screen. */
    private ButtonOption firstButton(YACLScreen menu, int tab) {
        return (ButtonOption) menu.config.categories().get(tab).groups().stream()
                .flatMap(group -> group.options().stream())
                .filter(ButtonOption.class::isInstance)
                .findFirst().orElseThrow();
    }

    /** An option by its key in the language file, of which the value has to be of that type. */
    @SuppressWarnings("unchecked")
    private <T> Option<T> option(YACLScreen menu, String key, Class<T> type) {
        String label = Component.translatable("sunflower.config." + key).getString();
        Option<?> option = menu.config.categories().stream()
                .flatMap(category -> category.groups().stream())
                .flatMap(group -> group.options().stream())
                .filter(candidate -> candidate.name().getString().equals(label))
                .findFirst().orElseThrow();
        type.cast(option.pendingValue());
        return (Option<T>) option;
    }

    private void openProfiles(YACLScreen menu, String name) {
        ButtonOption open = this.firstButton(menu, GENERAL_TAB);
        open.action().accept(menu, open);
        Minecraft.getInstance().gui.screen().children().stream()
                .filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .findFirst().orElseThrow().setValue(name);
    }

    private void click(Screen screen, String action) {
        String label = Component.translatable("sunflower.profiles." + action).getString();
        screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label))
                .findFirst().orElseThrow().onPress(null);
    }
}
