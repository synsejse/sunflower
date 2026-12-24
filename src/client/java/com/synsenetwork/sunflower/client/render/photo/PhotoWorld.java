package com.synsenetwork.sunflower.client.render.photo;

import com.synsenetwork.sunflower.client.render.environment.Atmosphere;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Shows the world at another time and in other weather than it has. Only what the client knows of the world changes,
 * and only while it stands still, so that neither its ticks nor the server have a say. {@link #restore} leaves nothing
 * behind.
 */
final class PhotoWorld {
    /** What the world goes on with after the photo. {@code thunder} counts without the rain, unlike in vanilla. */
    private record Original(ClockNetworkState clock, float rain, float thunder, float wetness) {
    }

    private final ClientLevel level;
    private final Atmosphere atmosphere;
    private final Holder<WorldClock> clock;
    private final PhotoSky own;
    private PhotoSky shown;
    /** {@code null} until something has changed. */
    private @Nullable Original original;

    PhotoWorld(ClientLevel level, Atmosphere atmosphere) {
        this.level = level;
        this.atmosphere = atmosphere;
        this.clock = level.registryAccess().getOrThrow(WorldClocks.OVERWORLD);

        float rain = level.getRainLevel(1);
        float weather = rain < 1 ? rain : 1 + level.getThunderLevel(1);
        this.own = new PhotoSky(level.getOverworldClockTime(), weather, atmosphere.wetness());
        this.shown = this.own;
    }

    /** What the world has without the photo mode. */
    PhotoSky own() {
        return this.own;
    }

    /** Whether the time and the weather make a difference here. */
    boolean hasSky() {
        return this.level.dimensionType().skybox() == Skybox.OVERWORLD;
    }

    /** Before anything of the frame is taken from the world, and only while that stands still. */
    void show(PhotoSky sky, Camera camera) {
        if (sky.equals(this.shown)) {
            return;
        }

        if (this.original == null) {
            this.original = this.original();
        }
        this.shown = sky;
        // Without a rate, as nothing but the photo mode moves this clock.
        this.change(new ClockNetworkState(sky.clockTime(), 0, 0), sky.rain(), sky.thunder(), sky.wetness());
        this.refreshSky(camera);
    }

    void restore(Camera camera) {
        if (this.original == null) {
            return;
        }

        this.change(this.original.clock, this.original.rain, this.original.thunder, this.original.wetness);
        this.refreshSky(camera);
        this.original = null;
    }

    private Original original() {
        ClockInstance time = this.level.clockManager().getInstance(this.clock);
        float rain = this.level.getRainLevel(1);
        // Vanilla only tells how much it thunders in full rain.
        this.level.setRainLevel(1);
        float thunder = this.level.getThunderLevel(1);
        return new Original(new ClockNetworkState(time.totalTicks(), time.partialTick(), time.rate()), rain, thunder,
                this.atmosphere.wetness());
    }

    private void change(ClockNetworkState time, float rain, float thunder, float wetness) {
        this.level.clockManager().handleUpdates(this.level.getGameTime(), Map.of(this.clock, time));
        this.level.setRainLevel(rain);
        this.level.setThunderLevel(thunder);
        this.atmosphere.setWetness(wetness);
    }

    /** Vanilla only looks at the clock and the weather once in a tick, and there are none. */
    private void refreshSky(Camera camera) {
        this.level.environmentAttributes().invalidateTickCache();
        EnvironmentAttributeProbe probe = camera.attributeProbe();
        Vec3 position = camera.position();
        probe.reset();
        probe.tick(this.level, position);
    }
}
