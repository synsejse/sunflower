package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.ProblemNotices;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.data.DebugView;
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
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

/** The settings screen and the screens behind its buttons, driven the way a player's clicks drive them. */
final class SettingsScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final int TAB_COUNT = 7;
    private static final int GENERAL_TAB = 0;
    private static final int PERFORMANCE_TAB = 1;
    private static final int LIGHTING_TAB = 2;
    private static final int DIAGNOSTICS_TAB = 6;
    private static final float SAVED_DIAMETER = 3;
    /** At the end of its slider. */
    private static final float MAX_DIAMETER = 5;

    SettingsScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** F9, its tabs, the device report, an upscaler that this device lacks, and profiles there and back. */
    void settings() {
        this.removedChoice();
        this.brokenFile();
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
        this.unsupportedUpscaler(menu, UpscalerKind.DLSS);
        this.unsupportedUpscaler(menu, UpscalerKind.DLSS_RAY_RECONSTRUCTION);
        this.context.runOnClient(client -> menu.tabNavigationBar.selectTab(LIGHTING_TAB, false));
        this.context.waitTicks(4);
        this.screenshot("settings_lighting");
        this.requirements(menu);
        this.savedSetting(menu);
        this.profiles(menu);
    }

    /** A choice that only another version has. As {@code null}, it would crash the settings screen. */
    private void removedChoice() {
        Path file = this.configFile();
        this.context.runOnClient(client -> {
            SunflowerConfig.HANDLER.save();
            try {
                String saved = Files.readString(file);
                String changed = saved.replaceFirst("debugView: \"\\w+\"", "debugView: \"REMOVED\"");
                if (changed.equals(saved)) {
                    throw new AssertionError("Found no debug view to change");
                }
                Files.writeString(file, changed);
            } catch (IOException e) {
                throw new AssertionError(e);
            }

            SunflowerConfig.load();
            if (SunflowerConfig.HANDLER.instance().debugView != DebugView.NONE) {
                throw new AssertionError("A removed debug view did not become the default");
            }
        });
    }

    /** A mistake in the file must not cost anyone the settings in it, which the next save would replace. */
    private void brokenFile() {
        Path file = this.configFile();
        Path copy = file.resolveSibling(file.getFileName() + ".broken");
        this.context.runOnClient(client -> {
            try {
                String saved = Files.readString(file);
                String broken = saved.replaceFirst(",", "");
                Files.writeString(file, broken);
                SunflowerConfig.load();
                if (!Files.readString(copy).equals(broken)) {
                    throw new AssertionError("The copy of the broken file is another one");
                }

                Files.delete(copy);
                Files.writeString(file, saved);
                SunflowerConfig.load();
                if (Files.exists(copy)) {
                    throw new AssertionError("A file without mistakes counts as broken");
                }
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
    }

    private Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("sunflower.json5");
    }

    /** What a control says it requires follows the other settings. */
    private void requirements(YACLScreen menu) {
        this.context.runOnClient(client -> {
            Option<Float> size = this.option(menu, "sun_diameter", Float.class);
            Option<Boolean> shadows = this.option(menu, "sun_shadows", Boolean.class);
            shadows.requestSet(false);
            this.checkRequires(size, "sun_shadows");
            shadows.requestSet(true);
            if (!size.available()) {
                throw new AssertionError("Nothing is missing, but a control stays switched off");
            }
        });
    }

    private void checkRequires(Option<?> option, String name) {
        String required = Component.translatable(
                "sunflower.config.requires", Component.translatable("sunflower.config." + name)).getString();
        if (option.available() || !option.description().text().getString().endsWith(required)) {
            throw new AssertionError("Expected \"" + required + "\", got " + option.description().text().getString());
        }
    }

    /** What has been saved is where Undo goes back to, and changing it back is another change to save. */
    private void savedSetting(YACLScreen menu) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.context.runOnClient(client -> {
            boolean vignette = config.vignette;
            Option<Boolean> option = this.option(menu, "vignette", Boolean.class);
            option.requestSet(!vignette);
            menu.finishOrSave();
            option.requestSet(vignette);
            if (!option.changed()) {
                throw new AssertionError("Changing a saved setting back is not a change");
            }

            menu.undo();
            if (config.vignette == vignette) {
                throw new AssertionError("Undo went back further than what was saved");
            }
            option.requestSet(vignette);
            menu.finishOrSave();
        });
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

    /** Only where one of them can't run, which then has to leave the picture at its native size and say so. */
    private void unsupportedUpscaler(YACLScreen menu, UpscalerKind kind) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.context.runOnClient(client -> {
            if (SunflowerRenderer.instance().picture.upscaler.whyNot(kind) != null) {
                this.option(menu, "upscaler", UpscalerKind.class).requestSet(kind);
                this.option(menu, "upscaling", UpscalingMode.class).requestSet(UpscalingMode.PERFORMANCE);
            }
        });
        this.context.waitTicks(10);
        this.screenshotNow("settings_unsupported_" + kind.name().toLowerCase(Locale.ROOT));

        this.context.runOnClient(client -> {
            if (config.upscaling == UpscalingMode.PERFORMANCE && config.upscaler == kind) {
                SunflowerRenderer renderer = SunflowerRenderer.instance();
                String report = renderer.deviceReport().shareable();
                if (renderer.currentFrame().upscaler() != null || !report.contains("not running")
                        || !this.option(menu, "taa", Boolean.class).available()) {
                    throw new AssertionError("Unsupported " + kind + " was not reported as not running");
                }
                if (client.gui.toastManager().getToast(SystemToast.class, ProblemNotices.TOAST) == null) {
                    throw new AssertionError("No notice says that " + kind + " can't run");
                }
            }
            menu.undo();
        });
    }

    /** Leaves the settings and the profile folder as they were. */
    private void profiles(YACLScreen menu) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        FrameGeneratorKind generator = config.frameGenerator;
        boolean shadows = config.sunShadows;
        float diameter = config.sunDiameter;
        String name = "Test-" + UUID.randomUUID().toString().substring(0, 12);
        Path file = FabricLoader.getInstance().getConfigDir().resolve("sunflower/profiles/profile-" + name + ".json");

        try {
            this.context.runOnClient(client -> {
                this.option(menu, "frame_generator", FrameGeneratorKind.class).requestSet(FrameGeneratorKind.DLSS);
                this.option(menu, "sun_shadows", Boolean.class).requestSet(true);
                this.option(menu, "sun_diameter", Float.class).requestSet(SAVED_DIAMETER);
                this.option(menu, "sun_shadows", Boolean.class).requestSet(false);
                if (this.option(menu, "sun_diameter", Float.class).available()
                        || config.sunDiameter != SAVED_DIAMETER) {
                    throw new AssertionError("A disabled slider lost its pending value");
                }

                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "save");
            });
            this.context.waitTicks(4);
            this.screenshot("settings_profiles");

            this.context.runOnClient(client -> {
                client.gui.screen().onClose();
                this.option(menu, "sun_shadows", Boolean.class).requestSet(true);
                this.option(menu, "sun_diameter", Float.class).requestSet(1f);
                this.option(menu, "frame_generator", FrameGeneratorKind.class).requestSet(generator);
                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() != menu || config.sunShadows || config.sunDiameter != SAVED_DIAMETER
                        || config.frameGenerator != FrameGeneratorKind.DLSS) {
                    throw new AssertionError("Named profile did not round-trip");
                }

                menu.undo();
                if (config.sunShadows != shadows || config.sunDiameter != diameter
                        || config.frameGenerator != generator) {
                    throw new AssertionError("Undo did not restore settings");
                }
            });

            // From a version with a setting and a choice that are gone, and a size that no slider reaches.
            Files.writeString(file, """
                    {"format":"sunflower-1","settings":
                    {"removed":3,"frame_generator":"REMOVED","sun_diameter":100,"sun_shadows":%s}}
                    """.formatted(!shadows));
            this.context.runOnClient(client -> {
                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() != menu || config.sunShadows == shadows || config.frameGenerator != generator) {
                    throw new AssertionError("A profile with unknown settings was refused");
                }
                if (config.sunDiameter <= SAVED_DIAMETER || config.sunDiameter > MAX_DIAMETER) {
                    throw new AssertionError("A size beyond its slider became " + config.sunDiameter);
                }
                menu.undo();
            });

            // A size that is no number. The profile screen has to stay open and nothing may change.
            Files.writeString(file, """
                    {"format":"sunflower-1","settings":{"sun_shadows":%s,"sun_diameter":"large"}}
                    """.formatted(!shadows));
            this.context.runOnClient(client -> {
                this.openProfiles(menu, name);
                this.click(client.gui.screen(), "load");
                if (client.gui.screen() == menu || config.sunShadows != shadows || config.sunDiameter != diameter) {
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
