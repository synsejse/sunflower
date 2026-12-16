package com.synsenetwork.sunflower.client.mixin.client.gui.screens.options;

import com.synsenetwork.sunflower.client.config.SunflowerConfigScreen;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds a direct Sunflower Settings entry at the top of vanilla's Video Settings screen. */
@Mixin(VideoSettingsScreen.class)
public abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
    private static final int FULL_ROW_WIDTH = 310;

    protected VideoSettingsScreenMixin(Screen lastScreen, Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("HEAD"))
    private void sunflower$addSettingsButton(CallbackInfo ci) {
        this.list.addBig(Button.builder(
                        Component.translatable("sunflower.settings.button"),
                        button -> this.minecraft.gui.setScreen(SunflowerConfigScreen.create(this)))
                .width(FULL_ROW_WIDTH)
                .build());
    }
}
