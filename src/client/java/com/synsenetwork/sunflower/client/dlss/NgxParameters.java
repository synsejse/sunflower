package com.synsenetwork.sunflower.client.dlss;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * An {@code NVSDK_NGX_Parameter} map: the names and values that NGX takes the settings and inputs of its features from.
 * They stay set until overwritten. One map per feature, so that none sees what another was given. Render thread only.
 */
public final class NgxParameters implements AutoCloseable {
    private final NgxLibrary library;
    final MemorySegment segment;
    /** The names as C strings, which are the same every frame. */
    private final Map<String, MemorySegment> names = new HashMap<>();
    private final Arena nameArena = Arena.ofShared();
    private boolean closed;

    NgxParameters(NgxLibrary library, MemorySegment segment) {
        this.library = library;
        this.segment = segment;
    }

    public void setInt(String name, int value) {
        try {
            this.library.setInt.invokeExact(this.segment, this.name(name), value);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_SetI", e);
        }
    }

    public void setUnsigned(String name, int value) {
        try {
            this.library.setUnsigned.invokeExact(this.segment, this.name(name), value);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_SetUI", e);
        }
    }

    public void setFloat(String name, float value) {
        try {
            this.library.setFloat.invokeExact(this.segment, this.name(name), value);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_SetF", e);
        }
    }

    public void setUnsignedLong(String name, long value) {
        try {
            this.library.setUnsignedLong.invokeExact(this.segment, this.name(name), value);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_SetULL", e);
        }
    }

    /** NGX reads what it points to only during the next call that takes the map. */
    public void setPointer(String name, MemorySegment value) {
        try {
            this.library.setPointer.invokeExact(this.segment, this.name(name), value);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_SetVoidPointer", e);
        }
    }

    /** @return empty if the map doesn't have it */
    public OptionalInt getInt(String name) {
        return this.get(this.library.getInt, "NVSDK_NGX_Parameter_GetI", name);
    }

    /** @return empty if the map doesn't have it */
    public OptionalInt getUnsigned(String name) {
        return this.get(this.library.getUnsigned, "NVSDK_NGX_Parameter_GetUI", name);
    }

    /** @return {@link Float#NaN} if the map doesn't have it */
    public float getFloat(String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(JAVA_FLOAT);
            int result = (int) this.library.getFloat.invokeExact(this.segment, this.name(name), value);
            return NgxLibrary.failed(result) ? Float.NaN : value.get(JAVA_FLOAT, 0);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_GetF", e);
        }
    }

    /** @return {@link MemorySegment#NULL} if the map doesn't have it */
    public MemorySegment getPointer(String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(ADDRESS);
            int result = (int) this.library.getPointer.invokeExact(this.segment, this.name(name), value);
            return NgxLibrary.failed(result) ? MemorySegment.NULL : value.get(ADDRESS, 0);
        } catch (Throwable e) {
            throw NgxLibrary.failure("NVSDK_NGX_Parameter_GetVoidPointer", e);
        }
    }

    private OptionalInt get(MethodHandle getter, String function, String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(JAVA_INT);
            int result = (int) getter.invokeExact(this.segment, this.name(name), value);
            return NgxLibrary.failed(result) ? OptionalInt.empty() : OptionalInt.of(value.get(JAVA_INT, 0));
        } catch (Throwable e) {
            throw NgxLibrary.failure(function, e);
        }
    }

    private MemorySegment name(String name) {
        return this.names.computeIfAbsent(name, this.nameArena::allocateFrom);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.library.destroyParameters(this.segment);
        this.nameArena.close();
    }
}
