package com.synsenetwork.sunflower.client.natives;

import com.synsenetwork.sunflower.Sunflower;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.function.Function;

/**
 * The vendors' ways of doing one thing that a setting chooses between. Each is loaded when it is first chosen, and
 * given up until the game exits once it has turned the machine down or failed on it.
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
    private final EnumSet<K> unusable;

    public Choices(Class<K> kinds, String purpose, Function<K, T> loader) {
        this.purpose = purpose;
        this.loader = loader;
        this.loaded = new EnumMap<>(kinds);
        this.unusable = EnumSet.noneOf(kinds);
    }

    /** @return {@code null} if the machine can't run it */
    public @Nullable T get(K kind) {
        if (this.unusable.contains(kind)) {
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
            Sunflower.LOGGER.info("No {} with {}: {}", this.purpose, kind, e.getMessage());
            this.unusable.add(kind);
            return null;
        }
    }

    /** For one that has failed while it ran. */
    public void giveUp(K kind, IllegalStateException failure) {
        Sunflower.LOGGER.error("No more {} with {}", this.purpose, kind, failure);
        this.unusable.add(kind);
    }
}
