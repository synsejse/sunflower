package com.synsenetwork.sunflower.client.natives;

import com.synsenetwork.sunflower.Sunflower;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.function.Function;

/**
 * The vendors' ways of doing one thing that a setting chooses between. Each is loaded when it is first chosen. One that
 * has turned the machine down is given up until the game exits, and one that has failed at its work until {@link #retry}.
 *
 * @param <K> what the setting names them by
 * @param <T> what does the work
 */
public final class Choices<K extends Enum<K>, T> {
    /** What they do, for messages. */
    private final String purpose;
    /** Throws {@code IllegalStateException} with the reason if the machine can't run one. */
    private final Function<K, T> loader;
    private final EnumMap<K, T> loaded;
    /** Why the ones that were given up can't be used. */
    private final EnumMap<K, String> reasons;

    public Choices(Class<K> kinds, String purpose, Function<K, T> loader) {
        this.purpose = purpose;
        this.loader = loader;
        this.loaded = new EnumMap<>(kinds);
        this.reasons = new EnumMap<>(kinds);
    }

    /** @return {@code null} if the machine can't run it */
    public @Nullable T get(K kind) {
        if (this.reasons.containsKey(kind)) {
            return null;
        }

        T known = this.loaded.get(kind);
        if (known != null) {
            return known;
        }

        try {
            T fresh = this.loader.apply(kind);
            this.loaded.put(kind, fresh);
            return fresh;
        } catch (IllegalStateException e) {
            String reason = this.reason(e);
            this.reasons.put(kind, reason);
            Sunflower.LOGGER.info("No {} with {}: {}", this.purpose, kind, reason);
            return null;
        }
    }

    /**
     * Loads it as {@link #get} does.
     *
     * @return why the machine can't run it, for the player, or {@code null} if it can
     */
    public @Nullable String whyNot(K kind) {
        this.get(kind);
        return this.reasons.get(kind);
    }

    /**
     * Whether the library and the device can run it, without creating a rendering context or changing which
     * vendor is selected.
     *
     * @return its version, or that it is unavailable and why
     */
    public String status(K kind, Function<T, String> describe) {
        T feature = this.get(kind);
        if (feature == null) {
            return "Unavailable (" + this.reasons.get(kind) + ")";
        }
        String version = describe.apply(feature);
        return version.isEmpty() ? "Available" : version;
    }

    /** For one that has failed while it ran. */
    public void giveUp(K kind, IllegalStateException failure) {
        Sunflower.LOGGER.error("No more {} with {}", this.purpose, kind, failure);
        this.reasons.put(kind, this.reason(failure));
    }

    /** Lets one that has failed while it ran try again, as its work has changed. */
    public void retry(K kind) {
        if (this.loaded.containsKey(kind)) {
            this.reasons.remove(kind);
        }
    }

    private String reason(IllegalStateException failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? "The vendor gave no reason for the failure" : message;
    }
}
