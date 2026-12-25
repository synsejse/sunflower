package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.util.ARGB;
import net.minecraft.world.BossEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.UUID;

/** Camera effects in the forest, with the same view before and during each effect. */
final class CameraEffectsScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Minimum increase on the riverbank, in steps of the screenshot's green channel. */
    private static final int MIN_NIGHT_GAIN = 15;
    /** The fog of a boss comes and goes over two seconds. */
    private static final int FOG_TICKS = 45;
    /** The darkness of a wither comes in one second and goes in four. */
    private static final int DARKENING_TICKS = 45;
    private static final int BRIGHTENING_TICKS = 105;
    /** How much of the green in the lower third of the picture has to be left at most, and at least. */
    private static final double MAX_DARKENED = 0.9;
    private static final double MIN_DARKENED = 0.4;
    /** Less than the side of a block that the player stands in front of. */
    private static final int SIDE_PIXELS = 160;
    private static final int GREEN_SHIFT = 8;

    CameraEffectsScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void forest() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.nightVision();
        this.bossFog();
        this.witherDarkness();
        this.toggleHud();
    }

    private void nightVision() {
        // The bottom third is the river and its banks, clear of the bright stars and nebulae.
        this.goTo(NIGHT, "14.823 70 58.499 -72.3 7");
        double dark = this.brightnessBelow(this.picture("camera_effects_night"));
        this.run("effect give @a night_vision infinite 0 true");
        double bright = this.brightnessBelow(this.picture("camera_effects_night_vision"));
        double stone = this.brightnessOf("stone");
        double iron = this.brightnessOf("iron_block");
        this.run("setblock 17 71 58 air");
        this.run("effect clear @a night_vision");
        LOGGER.info("With night vision, stone is {} of 255 bright and iron {}", stone, iron);
        if (bright < dark + MIN_NIGHT_GAIN) {
            throw new AssertionError("Night vision did not brighten the riverbank");
        }
        if (iron < stone) {
            throw new AssertionError("Iron is dark with night vision, " + iron + " next to " + stone);
        }
    }

    /** Green of a side of a block that fills the middle of the picture. */
    private double brightnessOf(String block) {
        this.goTo(NIGHT, "14.5 70 58.5 -90 0");
        this.run("fill 14 69 57 17 73 59 air");
        this.run("setblock 17 71 58 " + block);
        BufferedImage picture = this.picture("camera_effects_night_vision_" + block);
        return this.blockMean(picture, (picture.getWidth() - SIDE_PIXELS) / 2, (picture.getHeight() - SIDE_PIXELS) / 2,
                GREEN_SHIFT, SIDE_PIXELS);
    }

    private void bossFog() {
        // Request fog independently of the boss music and screen darkening flags.
        this.goTo(MORNING, "14.823 87 58.499 -72.3 16");
        double clear = this.ridgeContrast(this.picture("camera_effects_clear"));
        BossEvent boss = this.newBoss().setCreateWorldFog(true);
        this.updateBosses(ClientboundBossEventPacket.createAddPacket(boss));
        this.context.waitTicks(FOG_TICKS);
        double fogged = this.ridgeContrast(this.picture("camera_effects_boss_fog"));

        // The ordinary haze and shafts can be switched off without revealing the ridge.
        this.configure(config -> {
            config.fog = false;
            config.volumetricLight = false;
        });
        double alone = this.ridgeContrast(this.picture("camera_effects_boss_fog_only"));
        this.updateBosses(ClientboundBossEventPacket.createRemovePacket(boss.getId()));
        this.configure(config -> {
            config.fog = true;
            config.volumetricLight = true;
        });
        this.context.waitTicks(FOG_TICKS);
        double restored = this.ridgeContrast(this.picture("camera_effects_restored"));
        if (Math.max(fogged, alone) >= Math.min(clear, restored) / 2) {
            throw new AssertionError("Only the boss event should hide the distant ridge");
        }
    }

    private void witherDarkness() {
        this.goTo(MORNING, "14.823 87 58.499 -72.3 16");
        double usual = this.brightnessBelow(this.picture("camera_effects_without_wither"));
        BossEvent boss = this.newBoss().setDarkenScreen(true);
        this.updateBosses(ClientboundBossEventPacket.createAddPacket(boss));
        this.context.waitTicks(DARKENING_TICKS);
        double darkened = this.brightnessBelow(this.picture("camera_effects_wither"));

        this.updateBosses(ClientboundBossEventPacket.createRemovePacket(boss.getId()));
        // The next scene would start in the dark.
        this.context.waitTicks(BRIGHTENING_TICKS);
        if (darkened > MAX_DARKENED * usual || darkened < MIN_DARKENED * usual) {
            throw new AssertionError("A wither turned " + usual + " into " + darkened);
        }
    }

    private BossEvent newBoss() {
        return new ServerBossEvent(UUID.randomUUID(), Component.literal("Boss"),
                BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
    }

    private void updateBosses(ClientboundBossEventPacket packet) {
        this.context.runOnClient(client -> client.gui.hud.getBossOverlay().update(packet));
    }

    /** Standard deviation of green across the far treetops and the sky immediately above them. */
    private double ridgeContrast(BufferedImage picture) {
        long sum = 0;
        long squares = 0;
        int count = 0;
        for (int y = picture.getHeight() / 5; y < picture.getHeight() / 5 + picture.getHeight() / 6; y++) {
            for (int x = picture.getWidth() / 4; x < picture.getWidth() * 3 / 4; x++) {
                int green = ARGB.green(picture.getRGB(x, y));
                sum += green;
                squares += green * green;
                count++;
            }
        }
        double mean = (double) sum / count;
        return Math.sqrt((double) squares / count - mean * mean);
    }
}
