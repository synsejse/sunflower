package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.client.render.FrameStatus;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.hdr.HdrDisplay;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import dev.isxander.yacl3.api.ButtonOption;
import dev.isxander.yacl3.api.ConfigCategory;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.OptionEventListener;
import dev.isxander.yacl3.api.OptionGroup;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import dev.isxander.yacl3.api.controller.BooleanControllerBuilder;
import dev.isxander.yacl3.api.controller.ColorControllerBuilder;
import dev.isxander.yacl3.api.controller.CyclingListControllerBuilder;
import dev.isxander.yacl3.api.controller.EnumControllerBuilder;
import dev.isxander.yacl3.api.controller.EnumDropdownControllerBuilder;
import dev.isxander.yacl3.api.controller.FloatSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.IntegerSliderControllerBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** Builds Sunflower's YetAnotherConfigLib settings screen. Options are named after their translation keys. */
public final class SunflowerConfigScreen {
    private static final int FULL_TAB_WIDTH = 550;
    private static final float SLIDER_STEP = 0.05f;
    private static final float BLOOM_STEP = 0.01f;
    private static final float SUN_DIAMETER_STEP = 0.1f;
    private static final int BLAS_BUILD_STEP = 8;
    private static final int CLOUD_ALTITUDE_STEP = 4;

    private final SunflowerConfig defaults;
    private final SunflowerConfig config;
    private final Map<String, Option<?>> options = new LinkedHashMap<>();
    /** What {@link #requires} said last. */
    private final Map<String, String> required = new HashMap<>();
    private boolean refreshing;

    private SunflowerConfigScreen(SunflowerConfig defaults, SunflowerConfig config) {
        this.defaults = defaults;
        this.config = config;
    }

    public static Screen create(@Nullable Screen parent) {
        return YetAnotherConfigLib.create(SunflowerConfig.HANDLER, (defaults, config, builder) -> builder
                .title(Component.translatable("sunflower.config.title"))
                .categories(new SunflowerConfigScreen(defaults, config).categories())
                .save(() -> {
                    SunflowerConfig.HANDLER.save();
                    SunflowerRenderer renderer = SunflowerRenderer.instance();
                    if (renderer != null) {
                        renderer.applyConfig(Minecraft.getInstance());
                    }
                })).generateScreen(parent);
    }

    private List<ConfigCategory> categories() {
        List<ConfigCategory> categories = List.of(this.general(), this.performance(), this.lighting(),
                this.environment(), this.camera(), this.advanced(), this.diagnostics());
        this.refreshAvailability();
        return categories;
    }

    private ConfigCategory general() {
        return this.category("general",
                this.group("renderer",
                        this.enabled(),
                        ButtonOption.createBuilder()
                                .name(Component.translatable("sunflower.config.profiles"))
                                .text(Component.translatable("sunflower.profiles.manage"))
                                .description(this.description("profiles"))
                                .action((screen, button) -> Minecraft.getInstance().gui.setScreen(
                                        new ProfileScreen(screen, new SettingsProfiles(this.options))))
                                .build(),
                        this.toggle("traced_hands", c -> c.tracedHands, (c, value) -> c.tracedHands = value),
                        this.toggle("photo_mode", c -> c.photoMode, (c, value) -> c.photoMode = value)),
                this.group("effects",
                        this.toggle("special_portals", c -> c.specialPortals, (c, value) -> c.specialPortals = value),
                        this.toggle("portal_edge_effect", c -> c.portalEdgeEffect,
                                (c, value) -> c.portalEdgeEffect = value),
                        this.toggle("entity_dynamic_lights", c -> c.entityDynamicLights,
                                (c, value) -> c.entityDynamicLights = value)));
    }

    private ConfigCategory performance() {
        return this.category("performance",
                this.group("resolution",
                        this.reportButton(),
                        this.option("upscaler", c -> c.upscaler, (c, value) -> c.upscaler = value)
                                .description(kind -> this.description("upscaler",
                                        this.unavailable(renderer -> renderer.upscaler().whyNot(kind))))
                                .controller(opt -> EnumControllerBuilder.create(opt).enumClass(UpscalerKind.class))
                                .build(),
                        this.option("upscaling", c -> c.upscaling, (c, value) -> c.upscaling = value)
                                .controller(opt -> EnumControllerBuilder.create(opt).enumClass(UpscalingMode.class)
                                        .formatValue(this::resolution))
                                .build(),
                        this.toggle("taa", c -> c.taa, (c, value) -> c.taa = value),
                        this.toggle("fxaa", c -> c.fxaa, (c, value) -> c.fxaa = value)),
                this.group("hdr",
                        this.option("hdr", c -> c.hdr, (c, value) -> c.hdr = value)
                                .description(hdr -> this.description("hdr",
                                        this.unavailable(renderer -> renderer.hdr().display.whyNot())))
                                .controller(opt -> BooleanControllerBuilder.create(opt).formatValue(hdr ->
                                        Component.translatable(hdr ? "sunflower.config.hdr.auto"
                                                : "sunflower.config.hdr.sdr")))
                                .build(),
                        this.toggle("hdr_photos", c -> c.hdrPhotos, (c, value) -> c.hdrPhotos = value),
                        this.option("paper_white", c -> c.paperWhite, (c, value) -> c.paperWhite = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(HdrDisplay.MIN_PAPER_WHITE_NITS, HdrDisplay.MAX_PAPER_WHITE_NITS)
                                        .step(10)
                                        .formatValue(value -> Component.literal(value + " nits")))
                                .build(),
                        this.option("peak_brightness", c -> c.peakBrightness, (c, value) -> c.peakBrightness = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(HdrDisplay.MIN_PEAK_NITS, HdrDisplay.MAX_PEAK_NITS)
                                        .step(50)
                                        .formatValue(value -> Component.literal(value + " nits")))
                                .build()),
                this.group("generation",
                        this.option("frame_generator", c -> c.frameGenerator, (c, value) -> c.frameGenerator = value)
                                .description(kind -> this.description("frame_generator",
                                        this.unavailable(renderer -> renderer.frameGenerator().whyNot(kind))))
                                .controller(opt -> EnumControllerBuilder.create(opt)
                                        .enumClass(FrameGeneratorKind.class))
                                .build(),
                        this.toggle("frame_generation", c -> c.frameGeneration,
                                (c, value) -> c.frameGeneration = value),
                        this.option("frame_multiplier", c -> c.frameMultiplier,
                                        (c, value) -> c.frameMultiplier = value)
                                .description(value -> this.description("frame_multiplier",
                                        this.unavailable(renderer -> renderer.frameGenerator()
                                                .whyNot(this.config.frameGenerator, value))))
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(SunflowerConfig.MIN_FRAME_MULTIPLIER,
                                                SunflowerConfig.MAX_FRAME_MULTIPLIER)
                                        .step(1)
                                        .formatValue(value -> Component.literal(value + "x")))
                                .build(),
                        this.toggle("limit_generated_frames", c -> c.limitGeneratedFrames,
                                (c, value) -> c.limitGeneratedFrames = value)),
                this.group("warp",
                        this.toggle("frame_warp", c -> c.frameWarp, (c, value) -> c.frameWarp = value),
                        this.option("frame_warp_overscan", c -> c.frameWarpOverscan,
                                        (c, value) -> c.frameWarpOverscan = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(0, SunflowerConfig.MAX_FRAME_WARP_OVERSCAN).step(1)
                                        .formatValue(value -> this.percent(value / 100F)))
                                .build(),
                        this.slider("frame_warp_render_ahead", c -> c.frameWarpRenderAhead,
                                (c, value) -> c.frameWarpRenderAhead = value, 0, 1, SLIDER_STEP, this::percent),
                        this.toggle("frame_warp_debug", c -> c.frameWarpDebug,
                                (c, value) -> c.frameWarpDebug = value)),
                this.group("scene",
                        this.toggle("distant_terrain", c -> c.distantTerrain, (c, value) -> c.distantTerrain = value,
                                renderer -> renderer.distantTerrain().whyNot()),
                        this.toggle("distant_terrain_whole_save", c -> c.distantTerrainWholeSave,
                                (c, value) -> c.distantTerrainWholeSave = value),
                        this.option("distant_terrain_radius", c -> c.distantTerrainRadius,
                                        (c, value) -> c.distantTerrainRadius = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(DistantTerrain.MIN_CHUNKS, DistantTerrain.MAX_CHUNKS).step(4)
                                        .formatValue(value -> Component.translatable("sunflower.config.chunks", value)))
                                .build(),
                        this.option("distant_terrain_detail", c -> c.distantTerrainDetail,
                                        (c, value) -> c.distantTerrainDetail = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(DistantTerrain.MIN_DETAIL_BLOCKS, DistantTerrain.MAX_DETAIL_BLOCKS)
                                        .step(DistantTerrain.MIN_DETAIL_BLOCKS)
                                        .formatValue(value -> Component.translatable("sunflower.config.blocks", value)))
                                .build(),
                        this.option("offscreen_chunk_radius", c -> c.offscreenChunkRadius,
                                        (c, value) -> c.offscreenChunkRadius = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(0, 32).step(1)
                                        .formatValue(value -> value == 0
                                                ? Component.translatable("options.off")
                                                : Component.translatable("sunflower.config.chunks", value)))
                                .build(),
                        this.option("blas_builds_per_frame", c -> c.blasBuildsPerFrame,
                                        (c, value) -> c.blasBuildsPerFrame = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(8, 256).step(BLAS_BUILD_STEP))
                                .build()));
    }

    private ConfigCategory lighting() {
        return this.category("lighting",
                this.group("lighting",
                        this.toggle("sun_shadows", c -> c.sunShadows, (c, value) -> c.sunShadows = value),
                        this.toggle("soft_sun_shadows", c -> c.softSunShadows,
                                (c, value) -> c.softSunShadows = value, renderer -> renderer.denoisers().whyNot()),
                        this.slider("sun_diameter", c -> c.sunDiameter, (c, value) -> c.sunDiameter = value,
                                0.5f, 5, SUN_DIAMETER_STEP, value -> Component.literal(
                                        String.format(Locale.ROOT, "%.1f°", value))),
                        this.toggle("diffuse_gi", c -> c.diffuseGi, (c, value) -> c.diffuseGi = value),
                        this.option("light_paths", c -> c.lightPaths, (c, value) -> c.lightPaths = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(1, SunflowerConfig.MAX_LIGHT_PATHS).step(1))
                                .build(),
                        this.option("light_bounces", c -> c.lightBounces, (c, value) -> c.lightBounces = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(1, SunflowerConfig.MAX_LIGHT_BOUNCES).step(1))
                                .build(),
                        this.toggle("restir_pt", c -> c.restirPt, (c, value) -> c.restirPt = value),
                        this.toggle("specular_reflections", c -> c.specularReflections,
                                (c, value) -> c.specularReflections = value),
                        this.toggle("emissive_lights", c -> c.emissiveLights, (c, value) -> c.emissiveLights = value),
                        this.toggle("denoise_diffuse", c -> c.denoiseDiffuse,
                                (c, value) -> c.denoiseDiffuse = value, renderer -> renderer.denoisers().whyNot()),
                        this.toggle("denoise_specular", c -> c.denoiseSpecular,
                                (c, value) -> c.denoiseSpecular = value, renderer -> renderer.denoisers().whyNot())),
                this.group("intensities",
                        this.slider("sun_intensity", c -> c.sunIntensity, (c, value) -> c.sunIntensity = value,
                                0.2f, 2.5f, SLIDER_STEP, this::percent),
                        this.slider("ambient_intensity", c -> c.ambientIntensity,
                                (c, value) -> c.ambientIntensity = value, 0, 2.5f, SLIDER_STEP, this::percent),
                        this.slider("block_light_intensity", c -> c.blockLightIntensity,
                                (c, value) -> c.blockLightIntensity = value, 0, 2.5f, SLIDER_STEP, this::percent)));
    }

    private ConfigCategory environment() {
        return this.category("environment",
                this.group("atmosphere",
                        this.toggle("fog", c -> c.fog, (c, value) -> c.fog = value),
                        this.toggle("volumetric_light", c -> c.volumetricLight,
                                (c, value) -> c.volumetricLight = value),
                        this.toggle("lightshaft_smoke", c -> c.lightshaftSmoke,
                                (c, value) -> c.lightshaftSmoke = value),
                        this.toggle("colored_light_fog", c -> c.coloredLightFog,
                                (c, value) -> c.coloredLightFog = value),
                        this.toggle("denoise_volumetrics", c -> c.denoiseVolumetrics,
                                (c, value) -> c.denoiseVolumetrics = value),
                        this.slider("volumetric_intensity", c -> c.volumetricIntensity,
                                (c, value) -> c.volumetricIntensity = value, 0, 2, SLIDER_STEP, this::percent)),
                this.group("clouds",
                        this.toggle("clouds", c -> c.clouds, (c, value) -> c.clouds = value),
                        this.option("cloud_altitude", c -> c.cloudAltitude, (c, value) -> c.cloudAltitude = value)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt)
                                        .range(-96, 800).step(CLOUD_ALTITUDE_STEP))
                                .build(),
                        this.toggle("cloud_shadows", c -> c.cloudShadows, (c, value) -> c.cloudShadows = value)),
                this.group("sky_and_weather",
                        this.toggle("stars", c -> c.stars, (c, value) -> c.stars = value),
                        this.toggle("night_nebulae", c -> c.nightNebulae, (c, value) -> c.nightNebulae = value),
                        this.toggle("aurora", c -> c.aurora, (c, value) -> c.aurora = value),
                        this.toggle("mod_skies", c -> c.modSkies, (c, value) -> c.modSkies = value),
                        this.toggle("rainbows", c -> c.rainbows, (c, value) -> c.rainbows = value),
                        this.toggle("weather_effects", c -> c.weatherEffects,
                                (c, value) -> c.weatherEffects = value),
                        this.toggle("thunderstorms", c -> c.thunderstorms, (c, value) -> c.thunderstorms = value)),
                this.group("water_glass",
                        this.toggle("water_waves", c -> c.waterWaves, (c, value) -> c.waterWaves = value),
                        this.toggle("water_wakes", c -> c.waterWakes, (c, value) -> c.waterWakes = value),
                        this.toggle("water_caustics", c -> c.waterCaustics, (c, value) -> c.waterCaustics = value),
                        this.toggle("water_foam", c -> c.waterFoam, (c, value) -> c.waterFoam = value),
                        this.toggle("fancy_glass", c -> c.fancyGlass, (c, value) -> c.fancyGlass = value),
                        this.toggle("translucent_light", c -> c.translucentLight,
                                (c, value) -> c.translucentLight = value)),
                this.group("foliage",
                        this.toggle("foliage_subsurface", c -> c.foliageSubsurface,
                                (c, value) -> c.foliageSubsurface = value),
                        this.toggle("waving_foliage", c -> c.wavingFoliage, (c, value) -> c.wavingFoliage = value),
                        this.toggle("waving_leaves", c -> c.wavingLeaves, (c, value) -> c.wavingLeaves = value),
                        this.toggle("bending_plants", c -> c.bendingPlants, (c, value) -> c.bendingPlants = value)));
    }

    private ConfigCategory camera() {
        return this.category("camera",
                this.group("exposure",
                        this.slider("exposure", c -> c.exposure, (c, value) -> c.exposure = value,
                                0.25f, 2.5f, SLIDER_STEP, this::decimals),
                        this.toggle("eye_adaptation", c -> c.eyeAdaptation, (c, value) -> c.eyeAdaptation = value),
                        this.slider("eye_adaptation_strength", c -> c.eyeAdaptationStrength,
                                (c, value) -> c.eyeAdaptationStrength = value, 0, 1, SLIDER_STEP, this::percent)),
                this.group("post_processing",
                        this.toggle("bloom", c -> c.bloom, (c, value) -> c.bloom = value),
                        this.slider("bloom_strength", c -> c.bloomStrength, (c, value) -> c.bloomStrength = value,
                                0, 0.32f, BLOOM_STEP, this::decimals),
                        this.toggle("bloom_fog", c -> c.bloomFog, (c, value) -> c.bloomFog = value),
                        this.toggle("distant_light_bokeh", c -> c.distantLightBokeh,
                                (c, value) -> c.distantLightBokeh = value),
                        this.slider("saturation", c -> c.saturation, (c, value) -> c.saturation = value,
                                0, 2, SLIDER_STEP, this::percent),
                        this.slider("hue_keeping", c -> c.hueKeeping, (c, value) -> c.hueKeeping = value,
                                0, 1, SLIDER_STEP, this::percent),
                        this.toggle("vignette", c -> c.vignette, (c, value) -> c.vignette = value),
                        this.toggle("sharpening", c -> c.sharpening, (c, value) -> c.sharpening = value)));
    }

    private ConfigCategory advanced() {
        return this.category("advanced",
                this.group("materials",
                        this.toggle("integrated_pbr", c -> c.integratedPbr, (c, value) -> c.integratedPbr = value),
                        this.toggle("glowing_ores", c -> c.glowingOres, (c, value) -> c.glowingOres = value),
                        this.toggle("lava_crust", c -> c.lavaCrust, (c, value) -> c.lavaCrust = value),
                        this.toggle("rain_puddles", c -> c.rainPuddles, (c, value) -> c.rainPuddles = value),
                        this.toggle("texture_relief", c -> c.textureRelief, (c, value) -> c.textureRelief = value),
                        this.toggle("smooth_relief", c -> c.smoothRelief, (c, value) -> c.smoothRelief = value),
                        this.slider("default_roughness", c -> c.defaultRoughness,
                                (c, value) -> c.defaultRoughness = value, 0.05f, 1, SLIDER_STEP, this::decimals)),
                this.group("detail",
                        this.option("anisotropic_filter", c -> c.anisotropicFilter,
                                        (c, value) -> c.anisotropicFilter = value)
                                .controller(opt -> CyclingListControllerBuilder.create(opt)
                                        .values(SunflowerConfig.ANISOTROPY_LEVELS)
                                        .formatValue(value -> value == 1
                                                ? Component.translatable("options.off")
                                                : Component.literal(value + "x")))
                                .build(),
                        this.option("selection_outline", c -> c.selectionOutline,
                                        (c, value) -> c.selectionOutline = value)
                                .description(style -> this.description("selection_outline", style.description()))
                                .controller(opt -> EnumControllerBuilder.create(opt)
                                        .enumClass(SelectionOutlineStyle.class))
                                .build(),
                        this.option("selection_outline_color", c -> c.selectionOutlineColor,
                                        (c, value) -> c.selectionOutlineColor = value)
                                .controller(ColorControllerBuilder::create)
                                .build(),
                        this.slider("selection_outline_brightness", c -> c.selectionOutlineBrightness,
                                (c, value) -> c.selectionOutlineBrightness = value, 0, 5, SLIDER_STEP,
                                this::percent)));
    }

    private ConfigCategory diagnostics() {
        return this.category("diagnostics",
                this.group("debug",
                        this.reportButton(),
                        this.toggle("debug_overview", c -> c.debugOverview, (c, value) -> c.debugOverview = value),
                        this.toggle("debug_performance", c -> c.debugPerformance,
                                (c, value) -> c.debugPerformance = value),
                        this.toggle("debug_memory", c -> c.debugMemory, (c, value) -> c.debugMemory = value),
                        this.option("debug_view", c -> c.debugView, (c, value) -> c.debugView = value)
                                .description(view -> this.description("debug_view", view.description()))
                                // Too many to click through one by one.
                                .controller(EnumDropdownControllerBuilder::create)
                                .build()));
    }

    private ButtonOption reportButton() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return ButtonOption.createBuilder()
                .name(Component.translatable("sunflower.config.device_report"))
                .text(Component.translatable("sunflower.report.open"))
                .description(this.description("device_report"))
                .available(renderer != null)
                .action((screen, button) ->
                        Minecraft.getInstance().gui.setScreen(new DeviceReportScreen(screen, renderer)))
                .build();
    }

    private ConfigCategory category(String name, OptionGroup... groups) {
        boolean compact = Minecraft.getInstance().getWindow().getGuiScaledWidth() < FULL_TAB_WIDTH;
        return ConfigCategory.createBuilder()
                .name(Component.translatable("sunflower.config.category." + name + (compact ? ".short" : "")))
                .groups(List.of(groups))
                .build();
    }

    private OptionGroup group(String name, Option<?>... options) {
        return OptionGroup.createBuilder()
                .name(Component.translatable("sunflower.config.group." + name))
                .options(List.of(options))
                .build();
    }

    /** Not applied until saved, unlike all others, because it remeshes the whole world. */
    private Option<Boolean> enabled() {
        return Option.<Boolean>createBuilder()
                .name(Component.translatable("sunflower.config.enabled"))
                .description(this.description("enabled"))
                .addListener((option, event) -> this.changed("enabled", option, event))
                .binding(this.defaults.enabled, () -> this.config.enabled, value -> this.config.enabled = value)
                .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                .build();
    }

    private Option<Boolean> toggle(String name, Function<SunflowerConfig, Boolean> getter,
                                   BiConsumer<SunflowerConfig, Boolean> setter) {
        return this.option(name, getter, setter)
                .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                .build();
    }

    /** One that can only do something while {@code whyNot} returns {@code null}, see {@link #unavailable}. */
    private Option<Boolean> toggle(String name, Function<SunflowerConfig, Boolean> getter,
                                   BiConsumer<SunflowerConfig, Boolean> setter,
                                   Function<SunflowerRenderer, String> whyNot) {
        return this.option(name, getter, setter)
                .description(value -> this.description(name, this.unavailable(whyNot)))
                .controller(opt -> BooleanControllerBuilder.create(opt).onOffFormatter().coloured(true))
                .build();
    }

    private Option<Float> slider(String name, Function<SunflowerConfig, Float> getter,
                                 BiConsumer<SunflowerConfig, Float> setter, float min, float max, float step,
                                 Function<Float, Component> format) {
        return this.option(name, getter, setter)
                .controller(opt -> FloatSliderControllerBuilder.create(opt)
                        .range(min, max).step(step).formatValue(format::apply))
                .build();
    }

    private <T> Option.Builder<T> option(String name, Function<SunflowerConfig, T> getter,
                                         BiConsumer<SunflowerConfig, T> setter) {
        return Option.<T>createBuilder()
                .name(Component.translatable("sunflower.config." + name))
                .description(value -> this.description(name))
                .addListener((option, event) -> this.changed(name, option, event))
                .stateManager(new LiveSetting<>(getter.apply(this.defaults), getter.apply(this.config),
                        value -> setter.accept(this.config, value)));
    }

    private void changed(String name, Option<?> option, OptionEventListener.Event event) {
        if (event == OptionEventListener.Event.INITIAL) {
            this.options.put(name, option);
        } else if (event == OptionEventListener.Event.STATE_CHANGE && !this.refreshing) {
            this.refreshAvailability();
        }
    }

    private void refreshAvailability() {
        this.refreshing = true;
        try {
            this.options.forEach(this::updateAvailability);
        } finally {
            this.refreshing = false;
        }
    }

    private <T> void updateAvailability(String name, Option<T> option) {
        String required = this.requires(name);
        boolean isSame = Objects.equals(required, this.required.put(name, required));
        boolean available = required == null;
        if (option.available() == available && isSame) {
            return;
        }

        // YACL rolls back pending values when disabling a control. Preserve the player's choice for later.
        T pending = option.pendingValue();
        // Only a switch between the two makes it ask for the description again, which tells what is required.
        option.setAvailable(true);
        option.setAvailable(available);
        if (!option.pendingValue().equals(pending)) {
            option.requestSet(pending);
        }
    }

    private @Nullable String requires(String name) {
        SunflowerConfig c = this.config;
        return switch (name) {
            case "paper_white", "peak_brightness" ->
                    c.hdr || c.hdrPhotos || c.debugView == DebugView.HDR_BRIGHTNESS ? null : "hdr_output";
            case "hdr_photos" -> c.photoMode ? null : "photo_mode";
            case "distant_terrain_whole_save", "distant_terrain_radius", "distant_terrain_detail" ->
                    c.distantTerrain ? null : "distant_terrain";
            case "water_caustics" -> c.sunShadows ? null : "sun_shadows";
            case "soft_sun_shadows" -> !c.sunShadows ? "sun_shadows" : this.denoiserLibrary();
            case "sun_diameter" ->
                    c.sunShadows && !c.softSunShadows ? "soft_sun_shadows" : this.requires("soft_sun_shadows");
            case "water_wakes" -> c.waterWaves ? null : "water_waves";
            case "light_paths", "restir_pt" -> c.diffuseGi ? null : "diffuse_gi";
            case "light_bounces" -> c.diffuseGi || c.specularReflections || c.translucentLight ? null : "diffuse_gi";
            case "smooth_relief" -> !c.integratedPbr ? "integrated_pbr" : !c.textureRelief ? "texture_relief"
                    : !c.denoiseDiffuse ? "denoise_diffuse" : this.requires("denoise_diffuse");
            case "denoise_diffuse" -> !c.diffuseGi && !c.emissiveLights ? "diffuse_light" : this.otherDenoiser();
            case "denoise_specular" ->
                    !c.specularReflections && !c.emissiveLights ? "specular_light" : this.otherDenoiser();
            case "glowing_ores", "lava_crust", "texture_relief" -> c.integratedPbr ? null : "integrated_pbr";
            case "default_roughness" -> c.integratedPbr ? "plain_materials" : null;
            case "colored_light_fog", "entity_dynamic_lights" -> c.emissiveLights ? null : "emissive_lights";
            case "lightshaft_smoke" -> c.volumetricLight ? null : "volumetric_light";
            case "denoise_volumetrics", "volumetric_intensity" ->
                    c.volumetricLight || (c.emissiveLights && c.coloredLightFog) ? null : "volumes";
            case "cloud_altitude", "cloud_shadows" -> c.clouds ? null : "clouds";
            case "eye_adaptation_strength" -> c.eyeAdaptation ? null : "eye_adaptation";
            case "bloom_strength", "bloom_fog" -> c.bloom ? null : "bloom";
            case "portal_edge_effect" -> c.specialPortals ? null : "special_portals";
            case "frame_warp_overscan", "frame_warp_render_ahead", "frame_warp_debug" ->
                    c.frameWarp ? null : "frame_warp";
            case "frame_multiplier", "limit_generated_frames" -> c.frameGeneration ? null : "frame_generation";
            case "selection_outline_color" -> c.selectionOutline == SelectionOutlineStyle.CUSTOM_COLOR
                    ? null : "selection_outline.custom_color";
            case "selection_outline_brightness" -> c.selectionOutline == SelectionOutlineStyle.DEFAULT
                    || c.selectionOutline == SelectionOutlineStyle.OFF ? "custom_outline" : null;
            case "taa", "fxaa" -> c.upscaling == UpscalingMode.OFF || this.upscalerUnavailable() ? null : "native_aa";
            default -> null;
        };
    }

    /** What the switches of our denoisers require while the upscaler takes their place, or {@code null}. */
    private @Nullable String otherDenoiser() {
        boolean isReconstructed = this.config.upscaler == UpscalerKind.DLSS_RAY_RECONSTRUCTION
                && this.config.upscaling != UpscalingMode.OFF && !this.upscalerUnavailable();
        return isReconstructed ? "other_upscaler" : this.denoiserLibrary();
    }

    /** NVIDIA's NRD, if it is missing, or {@code null}. */
    private @Nullable String denoiserLibrary() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        boolean isMissing = renderer != null && renderer.isEnabled() && renderer.denoisers().whyNot() != null;
        return isMissing ? "denoiser_library" : null;
    }

    private boolean upscalerUnavailable() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isEnabled() && renderer.upscaler().whyNot(this.config.upscaler) != null;
    }

    private Component resolution(UpscalingMode mode) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled() || Minecraft.getInstance().level == null) {
            return mode.getDisplayName();
        }
        FrameStatus frame = renderer.currentFrame();
        if (frame == null || frame.view().bufferView() != DebugView.NONE || frame.mode() != mode) {
            return mode.getDisplayName();
        }
        return mode.getDisplayName().copy().append(" (" + frame.tracedWidth() + "×" + frame.tracedHeight() + ")");
    }

    /** @param more what to say after the option's own text */
    private OptionDescription description(String name, Component... more) {
        OptionDescription.Builder builder = OptionDescription.createBuilder()
                .text(Component.translatable("sunflower.config." + name + ".desc"))
                .text(more);
        String required = this.requires(name);
        if (required != null) {
            builder.text(Component.translatable("sunflower.config.requires",
                    Component.translatable("sunflower.config." + required)).withStyle(ChatFormatting.YELLOW));
        }
        return builder.build();
    }

    /**
     * @param whyNot why the renderer can't run what the option is set to, or {@code null} if it can
     * @return that as a warning, or nothing if it runs or while nothing is traced
     */
    private Component unavailable(Function<SunflowerRenderer, String> whyNot) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        String reason = renderer != null && renderer.isEnabled() ? whyNot.apply(renderer) : null;
        return reason == null
                ? Component.empty()
                : Component.translatable("sunflower.config.unavailable", reason).withStyle(ChatFormatting.RED);
    }

    private Component percent(float value) {
        return Component.literal(Math.round(value * 100) + "%");
    }

    private Component decimals(float value) {
        return Component.literal(String.format(Locale.ROOT, "%.2f", value));
    }
}
