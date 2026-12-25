package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.StateManager;

import java.util.function.Consumer;

/**
 * Applies changes to a setting at once, so that players can judge them behind the screen. Undo and Cancel go back to what
 * was last saved. YACL's own instant state would go back to what was set when the screen opened, even after Save.
 */
final class LiveSetting<T> implements StateManager<T> {
    private final T defaultValue;
    private final Consumer<T> setter;
    private T saved;
    private T value;
    private StateListener<T> listener = StateListener.noop();

    LiveSetting(T defaultValue, T value, Consumer<T> setter) {
        this.defaultValue = defaultValue;
        this.setter = setter;
        this.saved = value;
        this.value = value;
    }

    @Override
    public void set(T value) {
        T before = this.value;
        this.value = value;
        this.setter.accept(value);
        if (!before.equals(value)) {
            this.listener.onStateChange(before, value);
        }
    }

    @Override
    public T get() {
        return this.value;
    }

    /** Save calls it just before it writes the file. */
    @Override
    public void apply() {
        this.saved = this.value;
    }

    @Override
    public void resetToDefault(ResetAction action) {
        this.set(this.defaultValue);
    }

    @Override
    public void sync() {
        this.set(this.saved);
    }

    @Override
    public boolean isSynced() {
        return this.value.equals(this.saved);
    }

    @Override
    public boolean isDefault() {
        return this.value.equals(this.defaultValue);
    }

    @Override
    public void addListener(StateListener<T> listener) {
        this.listener = this.listener.andThen(listener);
    }
}
