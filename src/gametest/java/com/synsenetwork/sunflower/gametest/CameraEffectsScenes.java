package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.util.ARGB;
import net.minecraft.world.BossEvent;

import java.awt.image.BufferedImage;
import java.util.UUID;

/** Camera effects in the forest, with the same view before and during each effect. */
final class CameraEffectsScenes extends SceneGroup {
    /** Minimum increase on the riverbank, in steps of the screenshot's green channel. */
    private static final int MIN_NIGHT_GAIN = 15;
    /** The fog of a boss comes and goes over two seconds. */
    private static final int FOG_TICKS = 45;

    CameraEffectsScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void forest() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.nightVision();
        this.bossFog();
        this.toggleHud();
    }

    private void nightVision() {
        // The bottom third is the river and its banks, clear of the bright stars and nebulae.
        this.goTo(NIGHT, "14.823 70 58.499 -72.3 7");
        double dark = this.riverBrightness(this.picture("camera_effects_night"));
        this.run("effect give @a night_vision infinite 0 true");
        double bright = this.riverBrightness(this.picture("camera_effects_night_vision"));
        this.run("effect clear @a night_vision");
        if (bright < dark + MIN_NIGHT_GAIN) {
            throw new AssertionError("Night vision did not brighten the riverbank");
        }
    }

    private double riverBrightness(BufferedImage picture) {
        int top = picture.getHeight() * 2 / 3;
        long green = 0;
        for (int y = top; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                green += ARGB.green(picture.getRGB(x, y));
            }
        }
        return (double) green / ((picture.getHeight() - top) * picture.getWidth());
    }

    private void bossFog() {
        // Request fog independently of the boss music and screen darkening flags.
        this.goTo(MORNING, "14.823 87 58.499 -72.3 16");
        double clear = this.ridgeContrast(this.picture("camera_effects_clear"));
        BossEvent boss = new ServerBossEvent(UUID.randomUUID(), Component.literal("Fog"),
                BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS).setCreateWorldFog(true);
        this.context.runOnClient(client -> client.gui.hud.getBossOverlay()
                .update(ClientboundBossEventPacket.createAddPacket(boss)));
        this.context.waitTicks(FOG_TICKS);
        double fogged = this.ridgeContrast(this.picture("camera_effects_boss_fog"));

        // The ordinary haze and shafts can be switched off without revealing the ridge.
        this.configure(config -> {
            config.fog = false;
            config.volumetricLight = false;
        });
        double alone = this.ridgeContrast(this.picture("camera_effects_boss_fog_only"));
        this.context.runOnClient(client -> client.gui.hud.getBossOverlay()
                .update(ClientboundBossEventPacket.createRemovePacket(boss.getId())));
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
