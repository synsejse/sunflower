package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.photo.PhotoMode;
import com.synsenetwork.sunflower.client.render.photo.PhotoPose;
import com.synsenetwork.sunflower.client.render.photo.PhotoSettings;
import com.synsenetwork.sunflower.client.render.photo.PhotoSky;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The photo mode in a room with a bit of everything: sun and lamps, a mirror, glass, water, leaves and the player. */
final class PhotoModeScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    private static final int FEW_FRAMES = 40;
    private static final int MANY_FRAMES = 500;
    private static final int MAX_WAITING_TICKS = 6000;
    /** From when the test sets the clock to its end, as far as the world doesn't stand still. */
    private static final int MAX_PASSED_TICKS = 600;
    /** Of 255, how far the finished picture may be off the game's on average, as the denoiser isn't exact. */
    private static final double MAX_BRIGHTNESS_ERROR = 6;
    private static final double MAX_LARGE_PHOTO_ERROR = 3;
    /** Of 255. Both curves are the same below that. */
    private static final int MAX_SHADOW = 80;
    private static final double MAX_SHADOW_ERROR = 1.5;
    /** Linear Rec. 2020 to Rec. 709, the inverse of the matrix in hdr_present_pass.slang. */
    private static final double[][] REC_2020_TO_709 = {
            {1.660491, -0.587641, -0.072850}, {-0.124550, 1.132900, -0.008349}, {-0.018151, -0.100579, 1.118730}};

    PhotoModeScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void stillLife() {
        this.buildRoom();
        this.goTo(MORNING, "1752.5 -59.5 -4.5 -8 8");
        BufferedImage game = this.withoutHud("photo_game");

        Vec3 player = this.context.computeOnClient(client -> client.player.position());
        this.context.getInput().pressKey(InputConstants.KEY_F2);
        this.context.waitTicks(5);
        this.check(this.photoMode(PhotoMode::isOpen), "The screenshot key doesn't open the photo mode");
        long inactive = this.context.computeOnClient(client -> client.gui.screen().children().stream()
                .filter(child -> child instanceof AbstractWidget widget && !widget.active).count());
        this.check(inactive == 1, inactive + " controls are inactive, not only the tab that is open");
        this.screenshot("photo_opened");

        this.compareWithGame(game);
        this.takePhoto();
        this.takeHdrPhoto();
        this.lookThroughLens();
        this.flyThroughWall();
        this.coverWithDialog();

        this.context.getInput().pressKey(InputConstants.KEY_ESCAPE);
        this.context.waitTicks(5);
        this.check(!this.photoMode(PhotoMode::isOpen), "Escape doesn't close the photo mode");
        this.check(!this.context.computeOnClient(client -> client.gui.hud.isHidden()), "The HUD stays hidden");
        this.check(player.equals(this.context.computeOnClient(client -> client.player.position())),
                "The photo mode has moved the player");
        this.screenshot("photo_closed");
        this.changeSky();
        this.posePlayer();
    }

    private void buildRoom() {
        this.run("gamemode creative @a");
        this.visit("1752.5 -59.5 -4.5");
        this.run("fill 1744 -61 -8 1762 -52 14 stone_bricks hollow");
        this.run("fill 1745 -61 -7 1761 -61 13 polished_andesite");
        this.run("fill 1744 -57 0 1744 -54 9 air");
        this.run("fill 1747 -61 5 1751 -61 9 water");
        this.run("fill 1747 -62 5 1751 -62 9 sand");
        this.run("fill 1755 -60 9 1759 -57 9 iron_block");
        this.run("fill 1753 -60 4 1753 -58 6 red_stained_glass");
        this.run("fill 1756 -60 4 1756 -58 4 glass");
        this.run("setblock 1758 -60 5 lantern");
        this.run("setblock 1749 -60 11 oak_leaves[persistent=true]");
        this.run("setblock 1749 -59 11 oak_leaves[persistent=true]");
        this.run("setblock 1755 -60 6 torch");
        this.run("summon armor_stand 1754.5 -60 2.5 {Rotation:[160f,0f],ShowArms:1b,"
                + "equipment:{chest:{id:golden_chestplate},head:{id:iron_helmet}}}");
        this.run("item replace entity @a weapon.mainhand with minecraft:torch");
    }

    /** The more frames there are, the less there is left to change, and the game's picture is about as bright. */
    private void compareWithGame(BufferedImage game) {
        this.context.getInput().pressKey(InputConstants.KEY_H);
        this.settings(settings -> settings.player = settings.player.shown(false));
        this.waitForFrames(FEW_FRAMES);
        BufferedImage early = this.picture("photo_early");
        this.waitForFrames(MANY_FRAMES);
        BufferedImage late = this.picture("photo_late");
        this.waitForFrames(2 * MANY_FRAMES);
        BufferedImage later = this.picture("photo_later");

        double earlyError = this.difference(early, later);
        double lateError = this.difference(late, later);
        double brighter = this.brightness(later) - this.brightness(game);
        LOGGER.info("Photo mode: {} frames are {} of 255 off {} frames, {} frames {}. Brighter than the game by {}",
                FEW_FRAMES, earlyError, 2 * MANY_FRAMES, MANY_FRAMES, lateError, brighter);
        this.check(lateError < earlyError, "More frames don't make the picture better");
        this.check(Math.abs(brighter) < MAX_BRIGHTNESS_ERROR, "The photo mode's picture is " + brighter
                + " of 255 brighter than the game's");
    }

    /** Has to be the picture without the panel, as large as the window or twice that. */
    private void takePhoto() {
        this.context.getInput().pressKey(InputConstants.KEY_H);
        this.context.waitTicks(2);
        int before = this.photos().size();
        // The second one is taken before the file of the first is there.
        this.context.getInput().pressKey(InputConstants.KEY_F2);
        this.context.waitTick();
        this.context.getInput().pressKey(InputConstants.KEY_F2);
        this.context.waitFor(client -> this.photos().size() == before + 2);
        this.screenshot("photo_taken");

        BufferedImage usual = this.photo();
        this.settings(settings -> settings.photoScale = 2);
        this.context.waitTicks(2);
        this.waitForFrames(MANY_FRAMES);
        BufferedImage large = this.photo();
        this.settings(settings -> settings.photoScale = 1);
        this.check(large.getWidth() == 2 * usual.getWidth() && large.getHeight() == 2 * usual.getHeight(),
                "The large photo has " + large.getWidth() + "×" + large.getHeight() + " pixels");

        BufferedImage halved = new BufferedImage(usual.getWidth(), usual.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = halved.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(large, 0, 0, halved.getWidth(), halved.getHeight(), null);
        graphics.dispose();
        double error = this.difference(usual, halved);
        LOGGER.info("The large photo is {} of 255 off the usual one", error);
        this.check(error < MAX_LARGE_PHOTO_ERROR, "The large photo is " + error + " of 255 off the usual one");
    }

    /** Next to the SDR one, with the same shadows and brighter lamps. */
    private void takeHdrPhoto() {
        this.configure(config -> config.hdrPhotos = true);
        List<Path> files = this.savePhoto(2);
        this.configure(config -> config.hdrPhotos = false);
        Path hdrFile = files.getLast();
        this.check(hdrFile.toString().equals(files.getFirst().toString().replace(".png", "_hdr.png")),
                "The two photos are called " + files);
        this.checkSaysHdr10(hdrFile);

        BufferedImage sdr = this.picture(files.getFirst());
        BufferedImage hdr = this.picture(hdrFile);
        this.check(hdr.getSampleModel().getSampleSize(0) == Short.SIZE && hdr.getWidth() == sdr.getWidth()
                && hdr.getHeight() == sdr.getHeight(), "The HDR photo is " + hdr);
        int paperWhite = this.context.computeOnClient(client -> SunflowerConfig.HANDLER.instance().paperWhite);
        double shadowError = 0;
        int shadows = 0;
        double brightest = 0;
        for (int y = 0; y < sdr.getHeight(); y++) {
            for (int x = 0; x < sdr.getWidth(); x++) {
                double[] light = this.light(hdr, x, y, paperWhite);
                brightest = Math.max(brightest, Math.max(light[0], Math.max(light[1], light[2])));
                int color = sdr.getRGB(x, y);
                if (Math.max(ARGB.red(color), Math.max(ARGB.green(color), ARGB.blue(color))) > MAX_SHADOW) {
                    continue;
                }

                shadows++;
                shadowError += (Math.abs(this.encoded(light[0]) - ARGB.red(color))
                        + Math.abs(this.encoded(light[1]) - ARGB.green(color))
                        + Math.abs(this.encoded(light[2]) - ARGB.blue(color))) / 3;
            }
        }

        shadowError /= shadows;
        LOGGER.info("The HDR photo is {} of 255 off the SDR one in {} dark pixels, and up to {} times paper white",
                shadowError, shadows, brightest);
        this.check(shadowError < MAX_SHADOW_ERROR, "Shadows of the HDR photo are " + shadowError + " of 255 off");
        this.check(brightest > 1.5, "The HDR photo has no highlights");
    }

    /** By the chunk cICP before the pixels: Rec. 2020 colors with the PQ curve, as RGB in the full range. */
    private void checkSaysHdr10(Path file) {
        try {
            String bytes = Files.readString(file, StandardCharsets.ISO_8859_1);
            int chunk = bytes.indexOf("cICP\u0009\u0010\u0000\u0001");
            this.check(chunk > 0 && chunk < bytes.indexOf("IDAT"), "The HDR photo doesn't say what its numbers mean");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What an HDR10 display makes of a pixel: linear Rec. 709 light in units of paper white. */
    private double[] light(BufferedImage picture, int x, int y, int paperWhiteNits) {
        double[] rec2020 = new double[3];
        for (int color = 0; color < 3; color++) {
            double sample = Math.pow(picture.getRaster().getSample(x, y, color) / 65535.0, 32 / 2523.0);
            double light = Math.max(sample - 3424 / 4096.0, 0) / (2413 / 128.0 - 2392 / 128.0 * sample);
            rec2020[color] = Math.pow(light, 16384 / 2610.0) * 10000 / paperWhiteNits;
        }

        double[] rec709 = new double[3];
        for (int color = 0; color < 3; color++) {
            double[] row = REC_2020_TO_709[color];
            rec709[color] = Math.max(row[0] * rec2020[0] + row[1] * rec2020[1] + row[2] * rec2020[2], 0);
        }
        return rec709;
    }

    /** @return of 255, as in an SDR picture */
    private double encoded(double light) {
        return 255 * (light <= 0.0031308 ? 12.92 * light : 1.055 * Math.pow(light, 1 / 2.4) - 0.055);
    }

    private BufferedImage photo() {
        return this.picture(this.savePhoto(1).getFirst());
    }

    /** @return the new files, sorted by the length of their names */
    private List<Path> savePhoto(int files) {
        Set<Path> before = this.photos();
        AtomicInteger saved = new AtomicInteger();
        this.context.runOnClient(client -> SunflowerRenderer.instance().photoMode()
                .requestPhoto(message -> saved.incrementAndGet()));
        this.context.waitFor(client -> saved.get() == files, MAX_WAITING_TICKS);
        Set<Path> added = this.photos();
        added.removeAll(before);
        return added.stream().sorted(Comparator.comparingInt(file -> file.toString().length())).toList();
    }

    private void lookThroughLens() {
        this.settings(settings -> {
            settings.apertureCm = 12;
            settings.focusDistance = 7;
        });
        this.context.waitTicks(10);
        this.screenshot("photo_lens_at_first");
        this.waitForFrames(MANY_FRAMES);
        this.screenshot("photo_lens_near");
        this.settings(settings -> settings.focusDistance = 14);
        this.waitForFrames(MANY_FRAMES);
        this.screenshot("photo_lens_far");
        this.settings(settings -> {
            settings.apertureCm = 0;
            settings.exposureStops = 1;
            settings.contrast = 1.3F;
            settings.warmth = 0.5F;
            settings.roll = 12;
        });
        this.waitForFrames(FEW_FRAMES);
        this.screenshot("photo_look");
        this.context.getInput().pressKey(InputConstants.KEY_G);
        this.context.waitTicks(2);
        this.screenshot("photo_grid");
        this.context.getInput().pressKey(InputConstants.KEY_G);
    }

    private void flyThroughWall() {
        this.settings(settings -> settings.player = settings.player.shown(true));
        this.context.getInput().holdKey(InputConstants.KEY_S);
        this.context.waitTicks(40);
        this.context.getInput().releaseKey(InputConstants.KEY_S);
        this.waitForFrames(FEW_FRAMES);
        this.screenshot("photo_flown_back");
        double flown = this.context.computeOnClient(client ->
                client.gameRenderer.mainCamera().position().distanceTo(client.player.getEyePosition()));
        this.check(flown > 4, "The camera has flown only " + flown + " blocks");
    }

    /** Vanilla goes back to the same screen after one that a server shows. */
    private void coverWithDialog() {
        this.context.runOnClient(client -> {
            Screen photoScreen = client.gui.screen();
            client.gui.setScreen(new PauseScreen(false));
            client.gui.setScreen(photoScreen);
        });
        this.context.waitTicks(5);
        this.check(this.photoMode(PhotoMode::isOpen), "The photo mode isn't open although its screen is");
    }

    /** Of the photo alone, while the world goes on with its own time and weather. In front of the room's window. */
    private void changeSky() {
        this.goTo(MORNING, "1732.5 -58 12.5 -110 5");
        this.settle();
        this.context.getInput().pressKey(InputConstants.KEY_F2);
        this.context.waitTicks(5);
        this.context.clickScreenButton("sunflower.photo.tab.world");
        this.sky("photo_sky_moonlight", sky -> sky.atMinutes(21 * 60).withMoon(MoonPhase.FULL_MOON));

        this.context.getInput().pressKey(InputConstants.KEY_H);
        this.sky("photo_sky_moonlight_only", sky -> sky);
        this.sky("photo_sky_evening", sky -> sky.atMinutes(18 * 60 + 20));
        this.sky("photo_sky_rain", sky -> sky.withWeather(1));
        this.sky("photo_sky_after_rain", sky -> sky.withWeather(0));
        this.sky("photo_sky_thunderstorm", sky -> sky.withWeather(PhotoSky.MAX_WEATHER));

        this.context.getInput().pressKey(InputConstants.KEY_ESCAPE);
        this.context.waitTicks(5);
        this.check(this.context.computeOnClient(client -> client.level.getRainLevel(1) == 0
                        && Math.abs(client.level.getOverworldClockTime() - MORNING) < MAX_PASSED_TICKS),
                "The sky of the photo stays");
        this.screenshotNow("photo_sky_closed");
    }

    /** At the same place, seen from behind until the player turns around. */
    private void posePlayer() {
        this.context.getInput().pressKey(InputConstants.KEY_F2);
        this.context.waitTicks(5);
        this.context.clickScreenButton("sunflower.photo.tab.player");
        this.context.getInput().holdKey(InputConstants.KEY_S);
        this.context.waitTicks(12);
        this.context.getInput().releaseKey(InputConstants.KEY_S);

        this.screenshotNow("photo_player_tab");
        // The panel would cover the player.
        this.context.getInput().pressKey(InputConstants.KEY_H);
        this.settings(settings -> settings.player = settings.player.turned(150).lookingAtCamera(true));
        for (PhotoPose pose : PhotoPose.values()) {
            this.settings(settings -> settings.player = settings.player.inPose(pose));
            this.context.waitTicks(5);
            this.screenshotNow("photo_pose_" + pose.name().toLowerCase(Locale.ROOT));
        }
        this.context.getInput().pressKey(InputConstants.KEY_H);
        this.context.getInput().pressKey(InputConstants.KEY_ESCAPE);
        this.context.waitTicks(5);
    }

    private void sky(String name, UnaryOperator<PhotoSky> change) {
        this.settings(settings -> settings.sky = change.apply(settings.sky));
        // The next frame starts over.
        this.context.waitTick();
        this.waitForFrames(MANY_FRAMES);
        this.screenshotNow(name);
    }

    private BufferedImage withoutHud(String name) {
        this.run("item replace entity @a weapon.mainhand with minecraft:air");
        this.toggleHud();
        BufferedImage picture = this.picture(name);
        this.toggleHud();
        this.run("item replace entity @a weapon.mainhand with minecraft:torch");
        this.settle();
        return picture;
    }

    private void waitForFrames(int frames) {
        this.context.waitFor(client -> SunflowerRenderer.instance().photoMode().exposure().rawFrames() >= frames,
                MAX_WAITING_TICKS);
    }

    private void settings(Consumer<PhotoSettings> change) {
        this.context.runOnClient(client -> change.accept(SunflowerRenderer.instance().photoMode().settings()));
    }

    private <T> T photoMode(Function<PhotoMode, T> question) {
        return this.context.computeOnClient(client -> question.apply(SunflowerRenderer.instance().photoMode()));
    }

    private Set<Path> photos() {
        Path folder = this.context.computeOnClient(client -> client.gameDirectory.toPath().resolve("screenshots"));
        if (!Files.isDirectory(folder)) {
            return new HashSet<>();
        }

        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> file.toString().endsWith(".png")).collect(Collectors.toSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The mean of all channels, of 255. */
    private double brightness(BufferedImage picture) {
        return this.difference(picture, new BufferedImage(
                picture.getWidth(), picture.getHeight(), BufferedImage.TYPE_INT_RGB));
    }

    /** The mean of all channels, of 255. */
    private double difference(BufferedImage a, BufferedImage b) {
        long sum = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                int first = a.getRGB(x, y);
                int second = b.getRGB(x, y);
                for (int shift = 0; shift < 24; shift += 8) {
                    sum += Math.abs((first >> shift & 0xFF) - (second >> shift & 0xFF));
                }
            }
        }
        return sum / 3.0 / a.getWidth() / a.getHeight();
    }

    private void check(boolean holds, String problem) {
        if (!holds) {
            throw new AssertionError(problem);
        }
    }
}
