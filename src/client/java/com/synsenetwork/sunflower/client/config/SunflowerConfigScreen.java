package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import dev.isxander.yacl3.api.ConfigCategory;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.OptionGroup;
import dev.isxander.yacl3.api.StateManager;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import dev.isxander.yacl3.api.controller.BooleanControllerBuilder;
import dev.isxander.yacl3.api.controller.ColorControllerBuilder;
import dev.isxander.yacl3.api.controller.CyclingListControllerBuilder;
import dev.isxander.yacl3.api.controller.EnumControllerBuilder;
import dev.isxander.yacl3.api.controller.FloatSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.IntegerSliderControllerBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.awt.Color;
import java.util.Locale;

/** Builds Sunflower's YetAnotherConfigLib settings screen. */
public final class SunflowerConfigScreen {
    private static final float SLIDER_STEP = 0.05f;
    private static final int BLAS_BUILD_STEP = 8;
    private static final int CLOUD_ALTITUDE_STEP = 4;
    private static final float BLOOM_STEP = 0.01f;

    private final SunflowerConfig defaults;
    private final SunflowerConfig config;

    private SunflowerConfigScreen(SunflowerConfig defaults, SunflowerConfig config) {
        this.defaults = defaults;
        this.config = config;
    }

    public static Screen create(Screen parent) {
        return YetAnotherConfigLib.create(SunflowerConfig.HANDLER, (defaults, config, builder) -> {
            SunflowerConfigScreen screen = new SunflowerConfigScreen(defaults, config);
            return builder
                    .title(Component.translatable("sunflower.config.title"))
                    .category(ConfigCategory.createBuilder()
                            .name(Component.translatable("sunflower.config.category.general"))
                            .group(screen.rendererGroup())
                            .group(screen.lightingGroup())
                            .group(screen.materialsGroup())
                            .group(screen.atmosphereGroup())
                            .group(screen.waterGlassGroup())
                            .group(screen.foliageGroup())
                            .group(screen.cloudGroup())
                            .group(screen.skyAndWeatherGroup())
                            .group(screen.postProcessingGroup())
                            .group(screen.effectsGroup()) // Milestone #9
                            .group(screen.detailGroup()) // Milestone #10
                            .group(screen.sceneGroup())
                            .group(screen.debugGroup())
                            .build())
                    .save(() -> {
                        SunflowerConfig.HANDLER.save();
                        SunflowerRenderer renderer = SunflowerRenderer.instance();
                        if (renderer != null) {
                            renderer.applyConfig(Minecraft.getInstance());
                        }
                    });
        }).generateScreen(parent);
    }

    private OptionGroup rendererGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.renderer"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.enabled"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.enabled.desc")))
                        .binding(this.defaults.enabled, () -> this.config.enabled, value -> this.config.enabled = value)
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }

    private OptionGroup lightingGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.lighting"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.sun_shadows"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.sun_shadows.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.sunShadows, () -> this.config.sunShadows,
                                value -> this.config.sunShadows = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.diffuse_gi"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.diffuse_gi.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.diffuseGi, () -> this.config.diffuseGi,
                                value -> this.config.diffuseGi = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.specular_reflections"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.specular_reflections.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.specularReflections, () -> this.config.specularReflections,
                                value -> this.config.specularReflections = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.emissive_lights"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.emissive_lights.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.emissiveLights, () -> this.config.emissiveLights,
                                value -> this.config.emissiveLights = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.default_roughness"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.default_roughness.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.defaultRoughness, () -> this.config.defaultRoughness,
                                value -> this.config.defaultRoughness = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.05f, 1.0f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(String.format(Locale.ROOT, "%.2f", value))))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.sun_intensity"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.sun_intensity.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.sunIntensity, () -> this.config.sunIntensity,
                                value -> this.config.sunIntensity = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.2f, 2.5f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.ambient_intensity"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.ambient_intensity.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.ambientIntensity, () -> this.config.ambientIntensity,
                                value -> this.config.ambientIntensity = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 2.5f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.block_light_intensity"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.block_light_intensity.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.blockLightIntensity, () -> this.config.blockLightIntensity,
                                value -> this.config.blockLightIntensity = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 2.5f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.exposure"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.exposure.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.exposure, () -> this.config.exposure,
                                value -> this.config.exposure = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.25f, 2.5f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(String.format(Locale.ROOT, "%.2f", value))))
                        .build())
                .build();
    }

    // --- Milestone #4 ---
    private OptionGroup materialsGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.materials"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.integrated_pbr"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.integrated_pbr.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.integratedPbr, () -> this.config.integratedPbr,
                                value -> this.config.integratedPbr = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.glowing_ores"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.glowing_ores.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.glowingOres, () -> this.config.glowingOres,
                                value -> this.config.glowingOres = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.rain_puddles"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.rain_puddles.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.rainPuddles, () -> this.config.rainPuddles,
                                value -> this.config.rainPuddles = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.texture_relief"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.texture_relief.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.textureRelief, () -> this.config.textureRelief,
                                value -> this.config.textureRelief = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // ---

    private OptionGroup atmosphereGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.atmosphere"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.fog"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.fog.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.fog, () -> this.config.fog,
                                value -> this.config.fog = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.volumetric_light"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.volumetric_light.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.volumetricLight, () -> this.config.volumetricLight,
                                value -> this.config.volumetricLight = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.lightshaft_smoke"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.lightshaft_smoke.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.lightshaftSmoke, () -> this.config.lightshaftSmoke,
                                value -> this.config.lightshaftSmoke = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.colored_light_fog"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.colored_light_fog.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.coloredLightFog, () -> this.config.coloredLightFog,
                                value -> this.config.coloredLightFog = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.volumetric_intensity"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.volumetric_intensity.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.volumetricIntensity, () -> this.config.volumetricIntensity,
                                value -> this.config.volumetricIntensity = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 2.0f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .build();
    }

    // --- Milestone #6 ---
    private OptionGroup cloudGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.clouds"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.clouds"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.clouds.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.clouds, () -> this.config.clouds,
                                value -> this.config.clouds = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Integer>createBuilder()
                        .name(Component.translatable("sunflower.config.cloud_altitude"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.cloud_altitude.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.cloudAltitude, () -> this.config.cloudAltitude,
                                value -> this.config.cloudAltitude = value))
                        .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                .range(-96, 800)
                                .step(CLOUD_ALTITUDE_STEP))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.cloud_shadows"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.cloud_shadows.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.cloudShadows, () -> this.config.cloudShadows,
                                value -> this.config.cloudShadows = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- End of milestone #6 ---

    // --- Milestone #7 ---
    private OptionGroup foliageGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.foliage"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.foliage_subsurface"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.foliage_subsurface.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.foliageSubsurface, () -> this.config.foliageSubsurface,
                                value -> this.config.foliageSubsurface = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.waving_foliage"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.waving_foliage.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.wavingFoliage, () -> this.config.wavingFoliage,
                                value -> this.config.wavingFoliage = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.waving_leaves"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.waving_leaves.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.wavingLeaves, () -> this.config.wavingLeaves,
                                value -> this.config.wavingLeaves = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- Milestone #7 end ---

    // --- Milestone #3 ---
    private OptionGroup waterGlassGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.water_glass"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.water_waves"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.water_waves.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.waterWaves, () -> this.config.waterWaves,
                                value -> this.config.waterWaves = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.water_caustics"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.water_caustics.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.waterCaustics, () -> this.config.waterCaustics,
                                value -> this.config.waterCaustics = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.water_foam"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.water_foam.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.waterFoam, () -> this.config.waterFoam,
                                value -> this.config.waterFoam = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.fancy_glass"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.fancy_glass.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.fancyGlass, () -> this.config.fancyGlass,
                                value -> this.config.fancyGlass = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- End of milestone #3 ---

    // --- Milestone #9 ---
    private OptionGroup effectsGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.effects"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.special_portals"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.special_portals.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.specialPortals, () -> this.config.specialPortals,
                                value -> this.config.specialPortals = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.portal_edge_effect"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.portal_edge_effect.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.portalEdgeEffect, () -> this.config.portalEdgeEffect,
                                value -> this.config.portalEdgeEffect = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.entity_dynamic_lights"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.entity_dynamic_lights.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.entityDynamicLights, () -> this.config.entityDynamicLights,
                                value -> this.config.entityDynamicLights = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- End of Milestone #9 ---

    // --- Milestone #8 ---
    private OptionGroup skyAndWeatherGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.sky_and_weather"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.stars"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.stars.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.stars, () -> this.config.stars,
                                value -> this.config.stars = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.night_nebulae"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.night_nebulae.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.nightNebulae, () -> this.config.nightNebulae,
                                value -> this.config.nightNebulae = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.aurora"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.aurora.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.aurora, () -> this.config.aurora,
                                value -> this.config.aurora = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.rainbows"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.rainbows.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.rainbows, () -> this.config.rainbows,
                                value -> this.config.rainbows = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.weather_effects"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.weather_effects.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.weatherEffects, () -> this.config.weatherEffects,
                                value -> this.config.weatherEffects = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- End of milestone #8 ---

    // --- Milestone #10 ---
    private OptionGroup detailGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.detail"))
                .option(Option.<Integer>createBuilder()
                        .name(Component.translatable("sunflower.config.anisotropic_filter"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.anisotropic_filter.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.anisotropicFilter, () -> this.config.anisotropicFilter,
                                value -> this.config.anisotropicFilter = value))
                        .controller(opt -> CyclingListControllerBuilder.create(opt)
                                .values(1, 2, 4, 8, SunflowerConfig.MAX_ANISOTROPY)
                                .formatValue(value -> value == 1
                                        ? Component.translatable("options.off")
                                        : Component.literal(value + "x")))
                        .build())
                .option(Option.<SelectionOutlineStyle>createBuilder()
                        .name(Component.translatable("sunflower.config.selection_outline"))
                        .description(style -> OptionDescription.of(
                                Component.translatable("sunflower.config.selection_outline.desc"),
                                style.description()))
                        .stateManager(StateManager.createInstant(
                                this.defaults.selectionOutline, () -> this.config.selectionOutline,
                                value -> this.config.selectionOutline = value))
                        .controller(opt -> EnumControllerBuilder.create(opt).enumClass(SelectionOutlineStyle.class))
                        .build())
                .option(Option.<Color>createBuilder()
                        .name(Component.translatable("sunflower.config.selection_outline_color"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.selection_outline_color.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.selectionOutlineColor, () -> this.config.selectionOutlineColor,
                                value -> this.config.selectionOutlineColor = value))
                        .controller(ColorControllerBuilder::create)
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.selection_outline_brightness"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.selection_outline_brightness.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.selectionOutlineBrightness,
                                () -> this.config.selectionOutlineBrightness,
                                value -> this.config.selectionOutlineBrightness = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 5.0f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .build();
    }
    // --- Milestone #10 ---

    // --- Milestone #5 ---
    private OptionGroup postProcessingGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.post_processing"))
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.bloom"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.bloom.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.bloom, () -> this.config.bloom,
                                value -> this.config.bloom = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.bloom_strength"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.bloom_strength.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.bloomStrength, () -> this.config.bloomStrength,
                                value -> this.config.bloomStrength = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 0.32f)
                                .step(BLOOM_STEP)
                                .formatValue(value -> Component.literal(String.format(Locale.ROOT, "%.2f", value))))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.bloom_fog"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.bloom_fog.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.bloomFog, () -> this.config.bloomFog,
                                value -> this.config.bloomFog = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.distant_light_bokeh"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.distant_light_bokeh.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.distantLightBokeh, () -> this.config.distantLightBokeh,
                                value -> this.config.distantLightBokeh = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Float>createBuilder()
                        .name(Component.translatable("sunflower.config.saturation"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.saturation.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.saturation, () -> this.config.saturation,
                                value -> this.config.saturation = value))
                        .controller(opt -> FloatSliderControllerBuilder.create(opt)
                                .range(0.0f, 2.0f)
                                .step(SLIDER_STEP)
                                .formatValue(value -> Component.literal(Math.round(value * 100) + "%")))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.vignette"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.vignette.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.vignette, () -> this.config.vignette,
                                value -> this.config.vignette = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .option(Option.<Boolean>createBuilder()
                        .name(Component.translatable("sunflower.config.sharpening"))
                        .description(OptionDescription.of(Component.translatable("sunflower.config.sharpening.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.sharpening, () -> this.config.sharpening,
                                value -> this.config.sharpening = value))
                        .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                        .build())
                .build();
    }
    // --- End of milestone #5 ---

    private OptionGroup sceneGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.scene"))
                .option(Option.<Integer>createBuilder()
                        .name(Component.translatable("sunflower.config.offscreen_chunk_radius"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.offscreen_chunk_radius.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.offscreenChunkRadius, () -> this.config.offscreenChunkRadius,
                                value -> this.config.offscreenChunkRadius = value))
                        .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                .range(0, 32)
                                .step(1)
                                .formatValue(value -> value == 0
                                        ? Component.translatable("options.off")
                                        : Component.translatable("sunflower.config.chunks", value)))
                        .build())
                .option(Option.<Integer>createBuilder()
                        .name(Component.translatable("sunflower.config.blas_builds_per_frame"))
                        .description(OptionDescription.of(
                                Component.translatable("sunflower.config.blas_builds_per_frame.desc")))
                        .stateManager(StateManager.createInstant(
                                this.defaults.blasBuildsPerFrame, () -> this.config.blasBuildsPerFrame,
                                value -> this.config.blasBuildsPerFrame = value))
                        .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                .range(8, 256)
                                .step(BLAS_BUILD_STEP))
                        .build())
                .build();
    }

    private OptionGroup debugGroup() {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group.debug"))
                .option(Option.<DebugView>createBuilder()
                        .name(Component.translatable("sunflower.config.debug_view"))
                        .description(view -> OptionDescription.of(
                                Component.translatable("sunflower.config.debug_view.desc"), view.description()))
                        .stateManager(StateManager.createInstant(
                                this.defaults.debugView, () -> this.config.debugView,
                                value -> this.config.debugView = value))
                        .controller(opt -> EnumControllerBuilder.create(opt).enumClass(DebugView.class))
                        .build())
                .build();
    }
}
