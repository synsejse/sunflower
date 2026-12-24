package com.synsenetwork.sunflower.client.render.photo;

import net.minecraft.world.level.MoonPhase;

/**
 * The time and the weather in a photo.
 *
 * @param clockTime of the Overworld's clock, which starts at six in the morning of the world's first day
 * @param weather   clear at 0, rain at 1 and a thunderstorm at 2, with everything in between
 * @param wetness   how wet the ground is, from 0 to 1
 */
public record PhotoSky(long clockTime, float weather, float wetness) {
    static final int DAY_MINUTES = 24 * 60;
    public static final float MAX_WEATHER = 2;

    private static final int DAY_TICKS = MoonPhase.PHASE_LENGTH;
    /** From midnight to the hour at which the clock starts, and the moon changes. */
    private static final int CLOCK_START_TICKS = DAY_TICKS / 4;

    float rain() {
        return Math.min(this.weather, 1);
    }

    /** How much of a thunderstorm the rain is. */
    float thunder() {
        return Math.max(this.weather - 1, 0);
    }

    /** Since midnight. */
    public int minutes() {
        long ticks = Math.floorMod(this.clockTime + CLOCK_START_TICKS, DAY_TICKS);
        return (int) (ticks * DAY_MINUTES / DAY_TICKS);
    }

    public MoonPhase moonPhase() {
        return MoonPhase.values()[(int) Math.floorMod(Math.floorDiv(this.clockTime, DAY_TICKS), MoonPhase.COUNT)];
    }

    /** At another time of the same day, from one midnight to the next. */
    public PhotoSky atMinutes(int minutes) {
        long day = Math.floorDiv(this.clockTime + CLOCK_START_TICKS, DAY_TICKS);
        // The world's first day has no early morning. The moon is the same a cycle later.
        long firstWhole = day == 0 ? MoonPhase.COUNT : day;
        // Rounded so that the clock shows this minute.
        long ticks = Math.ceilDiv((long) minutes * DAY_TICKS, DAY_MINUTES);
        return new PhotoSky(firstWhole * DAY_TICKS + ticks - CLOCK_START_TICKS, this.weather, this.wetness);
    }

    /** At the same time of another day. */
    public PhotoSky withMoon(MoonPhase phase) {
        long days = phase.index() - this.moonPhase().index();
        return new PhotoSky(this.clockTime + days * DAY_TICKS, this.weather, this.wetness);
    }

    /** Rain makes the ground wet, which stays so after it. */
    public PhotoSky withWeather(float weather) {
        return new PhotoSky(this.clockTime, weather, Math.max(this.wetness, Math.min(weather, 1)));
    }

    public PhotoSky withWetness(float wetness) {
        return new PhotoSky(this.clockTime, this.weather, wetness);
    }
}
