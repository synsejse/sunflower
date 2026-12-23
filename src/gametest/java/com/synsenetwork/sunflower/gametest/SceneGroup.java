package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.RendererStats;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Scenes that share a theme, each in its own part of the world, with the means to set them up and look at them.
 * Nothing here waits for a fixed time: a picture is taken once all that has changed since the last one shows in it, see
 * {@link #settle}.
 */
abstract class SceneGroup {
    static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));
    static final boolean HAS_HDR_DISPLAY = "1".equals(System.getenv("RT_HDR"));

    static final int DAY_TICKS = 24000;
    static final int SUNRISE = 23600;
    static final int EARLY_MORNING = 900;
    static final int MORNING = 1950;
    static final int NOON = 6000;
    static final int GOLDEN_HOUR = 12450;
    static final int SUNSET = 12700;
    static final int DUSK = 13300;
    static final int NIGHT = 18000;

    /** More than half of the second that the denoiser averages light over, and all of what anti-aliasing takes. */
    private static final int SETTLE_TICKS = 12;
    /** Sunflower walks through all sections around the camera to mesh them, which takes it several frames. */
    private static final int QUIET_TICKS = 4;
    private static final int MAX_LOADING_TICKS = 1200;
    private static final long MAX_LOADING_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final long POLL_NANOS = TimeUnit.MICROSECONDS.toNanos(100);
    /** What commands say when there is nothing left to do for them. */
    private static final Pattern HARMLESS_FAILURE =
            Pattern.compile("No blocks were filled|Could not set the block|.* is already set to .*");

    /** What there is to wait for before the next picture. */
    private enum Change {
        NONE, SETTINGS, WORLD
    }

    /** The weather, with how strong vanilla has its two parts. */
    enum Weather {
        CLEAR(0, 0), RAIN(1, 0), THUNDER(1, 1);

        private final float rain;
        private final float thunder;

        Weather(float rain, float thunder) {
            this.rain = rain;
            this.thunder = thunder;
        }
    }

    final ClientGameTestContext context;
    private final TestSingleplayerContext world;
    private Change pending = Change.WORLD;

    SceneGroup(ClientGameTestContext context, TestSingleplayerContext world) {
        this.context = context;
        this.world = world;
    }

    /** Runs a command as the server, which has to succeed. */
    final void run(String command) {
        List<String> failures = new ArrayList<>();
        CommandSource output = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                failures.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return false;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        this.world.getServer().runOnServer(server -> server.getCommands()
                .performPrefixedCommand(server.createCommandSourceStack().withSource(output), command));

        failures.removeIf(failure -> HARMLESS_FAILURE.matcher(failure).matches());
        if (!failures.isEmpty()) {
            throw new AssertionError("/" + command + ": " + String.join(" ", failures));
        }
        this.pending = Change.WORLD;
    }

    /** Vanilla would fade it in and out over a hundred ticks. */
    final void setWeather(Weather weather) {
        this.run("weather " + weather.name().toLowerCase(Locale.ROOT) + " 1000000");
        this.world.getServer().runOnServer(server -> {
            server.overworld().setRainLevel(weather.rain);
            server.overworld().setThunderLevel(weather.thunder);
        });
        this.context.runOnClient(client -> {
            client.level.setRainLevel(weather.rain);
            client.level.setThunderLevel(weather.thunder);
        });
    }

    /** Presses a key that changes what the world looks like. */
    final void pressKey(int key) {
        this.context.getInput().pressKey(key);
        this.pending = Change.WORLD;
    }

    final void toggleHud() {
        this.context.runOnClient(client -> client.gui.hud.toggle());
    }

    final void reloadShaders() {
        CompletableFuture<Boolean> reload = new CompletableFuture<>();
        this.context.runOnClient(client -> SunflowerRenderer.instance().reloadShaders(reload::complete));
        this.context.waitFor(client -> reload.isDone());
        if (!reload.join()) {
            throw new AssertionError("The shaders didn't reload");
        }
    }

    /** Changes settings as the settings screen does, live. */
    final void configure(Consumer<SunflowerConfig> change) {
        this.context.runOnClient(client -> change.accept(SunflowerConfig.HANDLER.instance()));
        if (this.pending == Change.NONE) {
            this.pending = Change.SETTINGS;
        }
    }

    /** The picture and both kinds of light without the denoiser, and the light with it, which must be as bright. */
    final void denoiserShots(String name) {
        for (boolean denoises : new boolean[]{false, true}) {
            this.configure(config -> {
                config.denoiseDiffuse = denoises;
                config.denoiseSpecular = denoises;
            });
            String suffix = denoises ? "_denoised" : "_noisy";
            this.screenshot(name + suffix);
            for (DebugView view : new DebugView[]{DebugView.DIFFUSE_GI, DebugView.SPECULAR_GI}) {
                this.configure(config -> config.debugView = view);
                this.screenshot(name + suffix + "_" + view.name().toLowerCase(Locale.ROOT));
            }
            this.configure(config -> config.debugView = DebugView.NONE);
        }
    }

    final void goTo(int time, String pose) {
        this.run("time set " + time);
        this.run("tp @a " + pose);
    }

    /** Moves the player and waits for the terrain there, which commands can't change before. */
    final void visit(String pose) {
        this.run("tp @a " + pose);
        this.waitForTerrain();
    }

    final void goToDimension(String dimension, String pose) {
        this.run("execute in minecraft:" + dimension + " run tp @a " + pose);
    }

    /**
     * Waits until the terrain is complete and its light has settled. A changed world starts without any history, so
     * that no picture depends on the one before it, and eyes and weather don't have to get used to a new place.
     */
    final void settle() {
        if (this.pending == Change.NONE) {
            return;
        }

        if (this.pending == Change.WORLD) {
            this.waitForTerrain();
            this.context.runOnClient(client -> SunflowerRenderer.instance().resetHistory());
        }
        this.context.waitTicks(SETTLE_TICKS);
        this.context.runOnClient(client -> client.gui.toastManager().clear());
        this.pending = Change.NONE;
    }

    /** Waits until every chunk in view is there, and then for vanilla and Sunflower to be done with its sections. */
    private void waitForTerrain() {
        // The server sends the changes of a tick at its end.
        this.context.waitTick();
        this.world.getConnection().waitForClientboundPackets();
        this.world.getServer().runOnServer(this::loadChunks);
        this.context.waitFor(this::hasAllChunks, MAX_LOADING_TICKS);

        // Water and falling blocks go on changing sections, but only new terrain adds to them.
        int sections = 0;
        int quietTicks = 0;
        for (int tick = 0; quietTicks < QUIET_TICKS; tick++) {
            if (tick == MAX_LOADING_TICKS) {
                throw new AssertionError("The terrain is never complete");
            }
            this.context.waitTick();
            boolean isMeshed = this.context.computeOnClient(client -> client.levelRenderer.hasRenderedAllSections());
            int current = this.context.computeOnClient(client ->
                    SunflowerRenderer.instance().sections().instanceCount());
            quietTicks = isMeshed && current == sections ? quietTicks + 1 : 0;
            sections = current;
        }
    }

    /**
     * Has the server get all chunks in view ready to send. It can't keep up with its schedule here, as it waits for the
     * test between its ticks, and would then only take the chunks one step further in each of them.
     */
    private void loadChunks(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        ServerChunkCache chunks = player.level().getChunkSource();
        List<ChunkPos> missing = new ArrayList<>();
        player.getChunkTrackingView().forEach(missing::add);

        long deadline = Util.getNanos() + MAX_LOADING_NANOS;
        while (!missing.isEmpty()) {
            if (Util.getNanos() > deadline) {
                throw new AssertionError(missing.size() + " chunks never load");
            }
            if (!chunks.pollTask()) {
                LockSupport.parkNanos(POLL_NANOS);
                missing.removeIf(chunk -> chunks.chunkMap.getChunkToSend(chunk.pack()) != null);
            }
        }
    }

    private boolean hasAllChunks(Minecraft client) {
        if (client.gui.screen() instanceof LevelLoadingScreen || client.gui.overlay() != null) {
            return false;
        }

        ClientLevel level = client.level;
        List<ChunkPos> missing = new ArrayList<>();
        ChunkTrackingView.of(client.player.chunkPosition(), client.options.getEffectiveRenderDistance())
                .forEach(chunk -> {
                    if (level.getChunk(chunk.x(), chunk.z(), ChunkStatus.FULL, false) == null) {
                        missing.add(chunk);
                    }
                });
        return missing.isEmpty();
    }

    /** What the renderer reports once it has settled. */
    final RendererStats stats() {
        this.settle();
        return this.context.computeOnClient(client -> SunflowerRenderer.instance().stats());
    }

    final BufferedImage picture(String name) {
        return this.picture(this.screenshot(name));
    }

    final BufferedImage picture(Path file) {
        try {
            return ImageIO.read(file.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * How many edges of joined faces {@code DebugView.WIREFRAME} shows in a row of pixels, which are cyan. A line
     * counts once, however many pixels of the row it crosses.
     */
    final int joinedEdges(BufferedImage picture, int y, int startX, int endX) {
        int edges = 0;
        boolean onEdge = false;
        for (int x = startX; x < endX; x++) {
            int color = picture.getRGB(x, y);
            boolean cyan = (color >> 8 & 255) > 140 && (color & 255) > 140 && (color >> 16 & 255) < 100;
            if (cyan && !onEdge) {
                edges++;
            }
            onEdge = cyan;
        }
        return edges;
    }

    final Path screenshot(String name) {
        this.settle();
        return this.screenshotNow(name);
    }

    /** The first frame at another size, which needs new images. */
    final void screenshot(String name, int width, int height) {
        this.settle();
        this.context.takeScreenshot(
                TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS).withSize(width, height));
    }

    /** For what changes while it is looked at. */
    final Path screenshotNow(String name) {
        return this.context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS));
    }
}
