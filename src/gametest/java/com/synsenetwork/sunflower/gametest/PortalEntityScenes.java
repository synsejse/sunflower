package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.List;

/** Portals and what vanilla does to entities. */
final class PortalEntityScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Of 255. */
    private static final int MIN_GLOW = 150;
    /** The beam must be this bright by day, and may not leave a stripe on the wall behind it that is this dark. */
    private static final double MIN_BEAM = 200;
    private static final double MAX_BEAM_SHADOW = 15;
    /** A beacon looks for its pyramid every four seconds. */
    private static final int BEACON_TICKS = 80;
    private static final int GREEN_SHIFT = 8;
    private static final int PATTERN_PIXELS = 20;
    private static final double MIN_GRADIENT = 40;
    private static final double MIN_DIAMOND = 100;
    /** On average over the picture. */
    private static final double MIN_SHADOW = 0.3;
    /** How bright smoke under a roof is, compared to smoke in the sun. */
    private static final double MAX_SHADED_SMOKE = 0.85;

    PortalEntityScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** A Nether portal, an End portal in its frame and an End gateway, with and without their effects. */
    void portals() {
        this.run("gamemode creative @a");
        this.visit("600.5 -60 0.5");
        this.run("fill 596 -60 9 599 -56 9 obsidian");
        this.run("fill 597 -59 9 598 -57 9 nether_portal[axis=x]");
        this.run("fill 602 -60 6 604 -60 6 end_portal_frame[facing=south,eye=true]");
        this.run("fill 602 -60 10 604 -60 10 end_portal_frame[facing=north,eye=true]");
        this.run("fill 601 -60 7 601 -60 9 end_portal_frame[facing=east,eye=true]");
        this.run("fill 605 -60 7 605 -60 9 end_portal_frame[facing=west,eye=true]");
        this.run("fill 602 -60 7 604 -60 9 end_portal");
        this.run("setblock 608 -59 8 end_gateway");
        this.toggleHud();

        this.goTo(MORNING, "602.5 -58 1.5 0 15");
        this.screenshot("portals_morning");
        this.goTo(NIGHT, "602.5 -58 1.5 0 15");
        this.screenshot("portals_night");
        this.configure(config -> config.portalEdgeEffect = false);
        this.screenshot("portals_no_edges");
        this.configure(config -> config.specialPortals = false);
        this.screenshot("portals_plain");
        this.configure(config -> {
            config.specialPortals = true;
            config.portalEdgeEffect = true;
        });

        this.goTo(NIGHT, "597.6 -59.6 6.5 15 5");
        this.screenshot("nether_portal_closeup");
        this.goTo(NIGHT, "603.5 -58.5 4.5 0 45");
        this.screenshot("end_portal_closeup");
        this.goTo(NIGHT, "608.5 -59.8 4.5 0 0");
        this.screenshot("end_gateway_closeup");
    }

    /** Glints, a hurt cow, a lit TNT and a creeper about to explode, and a boat that has to stay dry. */
    void entityEffects() {
        this.visit("640.5 -60 0.5");
        String glint = "components:{\"minecraft:enchantment_glint_override\":true";
        this.run("summon armor_stand 637.5 -60 5.5 {Rotation:[180f,0f],ShowArms:1b,equipment:{"
                + "head:{id:\"minecraft:diamond_helmet\"," + glint + "}},"
                + "chest:{id:\"minecraft:netherite_chestplate\"," + glint + ",\"minecraft:trim\":"
                + "{material:\"minecraft:gold\",pattern:\"minecraft:sentry\"}}},"
                + "legs:{id:\"minecraft:iron_leggings\"," + glint + "}},"
                + "mainhand:{id:\"minecraft:trident\"," + glint + "}},"
                + "offhand:{id:\"minecraft:shield\"," + glint + "}}}}");
        this.run("summon item 639.5 -60 4 {Item:{id:\"minecraft:diamond_sword\"," + glint
                + "}},Motion:[0d,0d,0d],PickupDelay:32767s}");
        this.run("summon cow 641.5 -60 5.5 {NoAI:1b,Tags:[\"hurt\"],Rotation:[140f,0f]}");
        this.run("fill 644 -61 3 648 -61 8 water");
        this.run("summon oak_boat 646.5 -60.5 5.5 {Rotation:[60f,0f]}");
        this.goTo(MORNING, "640.5 -60 0.5 0 12");
        this.settle();
        this.run("damage @e[tag=hurt,limit=1] 1");
        this.context.waitTicks(3);
        this.screenshotNow("entity_glint_hurt");

        this.goTo(MORNING, "637.5 -60 3 0 10");
        this.screenshot("glint_closeup");
        this.context.waitTicks(20);
        this.screenshot("glint_moved");
        this.goTo(MORNING, "646.5 -58 2.5 0 45");
        this.screenshot("boat_closeup");

        this.goTo(MORNING, "641 -60 1.5 0 12");
        this.settle();
        this.run("summon creeper 640 -60 5 {NoAI:1b,Fuse:60s,ignited:1b,Tags:[\"fused\"],Rotation:[180f,0f]}");
        this.run("summon tnt 642.5 -60 4 {fuse:60s,Motion:[0d,0d,0d],Tags:[\"fused\"]}");
        this.context.waitTicks(20);
        // The flash is off half of the time.
        for (int shot = 0; shot < 4; shot++) {
            this.screenshotNow("fuse_flash_" + shot);
            this.context.waitTicks(3);
        }
        this.run("kill @e[tag=fused]");
    }

    /** A row of mobs and items that give light in the dark, then an explosion. */
    void entityLights() {
        this.visit("680.5 -60 0.5");
        this.run("fill 668 -60 10 693 -57 10 white_concrete");
        this.run("summon husk 670.5 -60 6.5 {NoAI:1b,HasVisualFire:1b,Rotation:[180f,0f]}");
        this.run("summon blaze 674.5 -60 6.5 {NoAI:1b,Rotation:[180f,0f]}");
        this.run("summon magma_cube 677.5 -60 6.5 {NoAI:1b,Size:1,Rotation:[180f,0f]}");
        this.run("summon allay 680.5 -59 6.5 {NoAI:1b,Rotation:[180f,0f]}");
        this.run("summon glow_squid 683.5 -60 6.5 {NoAI:1b,NoGravity:1b,Rotation:[180f,0f]}");
        this.run("summon end_crystal 687.5 -60 6.5 {ShowBottom:0b}");
        this.run("summon pig 691.5 -60 6.5 {NoAI:1b,Glowing:1b,Rotation:[180f,0f]}");
        this.run("summon item 676 -60 3.5 {Item:{id:\"minecraft:soul_lantern\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.run("summon item 685 -60 3.5 {Item:{id:\"minecraft:blaze_rod\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.run("setblock 672 -60 4 oak_fence");
        this.goTo(NIGHT, "680.5 -58 -6.5 0 10");
        this.screenshot("entity_lights");
        this.configure(config -> config.entityDynamicLights = false);
        this.screenshot("entity_lights_off");
        this.configure(config -> {
            config.entityDynamicLights = true;
            config.debugView = DebugView.RESTIR_DI;
        });
        this.screenshot("entity_lights_debug");
        this.configure(config -> config.debugView = DebugView.NONE);

        // Far enough from the crystal, which would explode with it.
        this.visit("710.5 -58 -6.5 0 10");
        this.glowingParticles();
        this.run("fill 706 -60 4 706 -58 4 stone");
        this.settle();
        this.run("summon tnt 710.5 -60 6.5 {fuse:5s,Motion:[0d,0d,0d]}");
        for (int shot = 0; shot < 6; shot++) {
            this.context.waitTicks(2);
            this.screenshotNow("explosion_" + shot);
        }
        this.toggleHud();
    }

    /** Holes eat up the dragon while more and more light comes out of it, until it is gone. */
    void dragonDeath() {
        this.visit("760.5 -58 -20.5 0 -10");
        this.toggleHud();
        this.goTo(NIGHT, "760.5 -58 -20.5 0 -10");
        this.settle();
        this.run("summon ender_dragon 760.5 -52 8.5 {DragonPhase:10,Health:0f,Rotation:[30f,0f]}");
        // It dies for 200 ticks.
        for (int shot = 0; shot < 4; shot++) {
            this.context.waitTicks(40);
            this.screenshotNow("dragon_death_" + shot);
        }
        this.context.waitTicks(60);
        this.toggleHud();
    }

    /** The beam is light: it shines by day as well and lets the sun through. */
    void beacon() {
        this.visit("800.5 -60 8.5 180 0");
        this.run("fill 790 -60 -6 811 -45 -6 white_concrete");
        this.run("fill 799 -61 -1 801 -61 1 iron_block");
        this.run("setblock 800 -60 0 beacon");
        this.toggleHud();
        this.goTo(NOON, "800.5 -60 8.5 180 -20");
        this.context.waitTicks(BEACON_TICKS);
        BufferedImage picture = this.picture("beacon");
        this.goTo(NIGHT, "800.5 -60 8.5 180 -20");
        this.screenshot("beacon_night");
        this.toggleHud();

        int row = picture.getHeight() / 2;
        int blockPixels = picture.getWidth() / 200;
        double beam = this.blockMean(picture, (picture.getWidth() - blockPixels) / 2, row, GREEN_SHIFT, blockPixels);
        if (beam < MIN_BEAM) {
            throw new AssertionError("The beam of a beacon is dull: " + beam);
        }

        // The shadow would fall to the right.
        double brightest = 0;
        double darkest = 255;
        for (int x = 11 * picture.getWidth() / 20; x < 7 * picture.getWidth() / 10; x += blockPixels) {
            double mean = this.blockMean(picture, x, row, GREEN_SHIFT, blockPixels);
            brightest = Math.max(brightest, mean);
            darkest = Math.min(darkest, mean);
        }
        if (brightest - darkest > MAX_BEAM_SHADOW) {
            throw new AssertionError("The beam of a beacon casts a shadow: " + darkest + " next to " + brightest);
        }
    }

    /** Patterns that are partly see-through, on a banner and on a shield. */
    void banners() {
        this.visit("840.5 -60 1.7 180 0");
        String patterns = "[{pattern:\"minecraft:creeper\",color:\"green\"},"
                + "{pattern:\"minecraft:gradient\",color:\"red\"}]";
        this.run("setblock 840 -60 0 white_banner[rotation=0]{patterns:" + patterns + "}");
        this.run("summon armor_stand 838.5 -60 0.5 {Rotation:[0f,0f],ShowArms:1b,equipment:{offhand:{"
                + "id:\"minecraft:shield\",components:{\"minecraft:base_color\":\"white\","
                + "\"minecraft:banner_patterns\":" + patterns + "}}}}");
        this.toggleHud();
        this.goTo(NOON, "840.8 -60 3 180 5");
        this.screenshot("patterns");
        this.goTo(NOON, "840.5 -60.4 1.7 180 0");
        BufferedImage picture = this.picture("banner_closeup");
        this.toggleHud();

        // The red covers less and less of the white cloth from top to bottom, here between the creeper's eyes.
        int middle = (picture.getWidth() - PATTERN_PIXELS) / 2;
        double top = this.blockMean(picture, middle, picture.getHeight() / 5, GREEN_SHIFT, PATTERN_PIXELS);
        double below = this.blockMean(picture, middle, 9 * picture.getHeight() / 20, GREEN_SHIFT, PATTERN_PIXELS);
        if (below - top < MIN_GRADIENT) {
            throw new AssertionError("The gradient on the banner covers all of it: " + top + " above " + below);
        }
    }

    /** An item without any thickness, and the shadow of what an invisible armor stand behind the camera wears. */
    void flatAndInvisible() {
        this.visit("880.5 -60 0.5");
        this.run("fill 876 -60 6 885 -56 6 black_concrete");
        this.run("summon item_display 880.5 -58.4 4 {item:{id:\"minecraft:diamond\"},transformation:{"
                + "scale:[1f,1f,0f],translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],"
                + "right_rotation:[0f,0f,0f,1f]}}");
        // Behind the camera, which looks at where its head's shadow falls.
        this.run("summon armor_stand 881.3 -60 1.6 {Invisible:1b,Tags:[\"invisible\"],"
                + "equipment:{head:{id:\"minecraft:stone\"}}}");
        this.toggleHud();
        this.goTo(NOON, "880.5 -60 0.5 0 0");
        BufferedImage flat = this.picture("flat_display");
        this.goTo(MORNING, "880.5 -60 0.5 90 40");
        BufferedImage shaded = this.picture("invisible_armor_stand");
        this.run("kill @e[tag=invisible]");
        BufferedImage sunny = this.picture("no_armor_stand");
        this.toggleHud();

        double diamond = this.middleOf(flat);
        double shadow = this.difference(sunny, shaded, PATTERN_PIXELS).absolute();
        LOGGER.info("A flat diamond is {} of 255 bright, the shadow of an invisible armor stand is {} of 255 deep",
                diamond, shadow);
        if (diamond < MIN_DIAMOND) {
            throw new AssertionError("A display without any thickness is missing: " + diamond);
        }
        if (shadow < MIN_SHADOW) {
            throw new AssertionError("What an invisible armor stand wears has no shadow: " + shadow);
        }
    }

    /** Smoke under a roof, then in the sun, between fires that cast no shadows. */
    void smokeInShade() {
        this.visit("898.5 -60 8.5");
        this.run("fill 890 -61 0 906 -61 8 smooth_quartz");
        this.run("fill 894 -56 0 902 -56 7 spruce_planks");
        this.run("setblock 892 -60 3 netherrack");
        this.run("setblock 892 -59 3 fire");
        this.run("setblock 905 -60 3 campfire");
        this.toggleHud();
        this.goTo(NOON, "898.5 -60 8.5 180 0");
        this.settle();
        this.run("particle campfire_signal_smoke 898.5 -58.4 3.5 0.2 0.2 0.2 0 12 force @a");
        double shaded = this.middleOf(this.picture("smoke_in_shade"));
        this.run("fill 894 -56 0 902 -56 7 air");
        double sunny = this.middleOf(this.picture("smoke_in_sun"));
        this.toggleHud();

        LOGGER.info("Smoke is {} of 255 bright under a roof and {} in the sun", shaded, sunny);
        if (shaded > MAX_SHADED_SMOKE * sunny) {
            throw new AssertionError("The sun shines on smoke under a roof: " + shaded + " of " + sunny);
        }
    }

    private double middleOf(BufferedImage picture) {
        return this.blockMean(picture, (picture.getWidth() - PATTERN_PIXELS) / 2,
                (picture.getHeight() - PATTERN_PIXELS) / 2, GREEN_SHIFT, PATTERN_PIXELS);
    }

    /** Soul flames, wax and sparks are as bright without any light around them. Smoke isn't. */
    private void glowingParticles() {
        this.settle();
        List<String> particles =
                List.of("soul_fire_flame 707.5", "wax_on 709.5", "electric_spark 711.5", "smoke 713.5");
        for (String particle : particles) {
            this.run("particle " + particle + " -57.5 3.5 0.2 0.2 0.2 0 8 force @a");
        }
        this.context.waitTicks(2);
        BufferedImage picture = this.picture(this.screenshotNow("glowing_particles"));

        // The sky ends above this.
        int bluest = 0;
        for (int y = 2 * picture.getHeight() / 5; y < 3 * picture.getHeight() / 4; y++) {
            for (int x = picture.getWidth() / 4; x < 3 * picture.getWidth() / 4; x++) {
                bluest = Math.max(bluest, ARGB.blue(picture.getRGB(x, y)));
            }
        }
        if (bluest < MIN_GLOW) {
            throw new AssertionError("Soul flames are dark: " + bluest);
        }
    }
}
