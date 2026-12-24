package com.synsenetwork.sunflower.client.scene.dynamic;

import net.minecraft.client.renderer.texture.DynamicTexture;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Textures that are painted on the CPU, each for as long as something in view has it. */
final class PaintedTextures<K> {
    private final Map<K, DynamicTexture> textures = new HashMap<>();
    private final Set<K> inView = new HashSet<>();

    /** Drops the textures that the last frame didn't show. */
    void beginFrame() {
        this.textures.entrySet().removeIf(entry -> {
            if (this.inView.contains(entry.getKey())) {
                return false;
            }

            entry.getValue().close();
            return true;
        });
        this.inView.clear();
    }

    DynamicTexture of(K key, Supplier<DynamicTexture> paint) {
        this.inView.add(key);
        return this.textures.computeIfAbsent(key, _ -> paint.get());
    }

    boolean isEmpty() {
        return this.textures.isEmpty();
    }

    void clear() {
        this.textures.values().forEach(DynamicTexture::close);
        this.textures.clear();
        this.inView.clear();
    }
}
