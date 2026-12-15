package com.synsenetwork.sunflower.client.config;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Optional Mod Menu integration; only instantiated when Mod Menu is installed. */
public final class SunflowerModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return SunflowerConfigScreen::create;
    }
}
