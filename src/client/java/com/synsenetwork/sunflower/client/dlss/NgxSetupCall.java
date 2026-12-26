package com.synsenetwork.sunflower.client.dlss;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;

import java.lang.foreign.MemorySegment;
import java.nio.LongBuffer;
import java.util.concurrent.CompletableFuture;

/**
 * One of the functions that ready NGX or a feature of it, which can't be called like the others:
 *
 * <ul>
 * <li>The driver looks up which file its caller lies in and brings the game down if there is none, as with the code
 * that the JVM generates for calls through {@code java.lang.foreign}. So LWJGL's libffi makes the call, whose code is
 * in a file.</li>
 * <li>They need more stack than Java threads have by default, the game's render thread among them. So each call runs
 * on a thread of its own, which the caller waits for.</li>
 * </ul>
 */
final class NgxSetupCall {
    /** What programs in C have on Linux. NGX takes a little over one megabyte. */
    private static final long STACK_BYTES = 8L << 20;

    private final long function;
    /** What libffi knows of the arguments. Stays allocated, as NGX stays loaded until the game exits. */
    private final FFICIF signature = FFICIF.calloc();
    private final int argumentCount;

    /** @param arguments pointers and {@code int}s, for a function that returns an {@code int} */
    NgxSetupCall(MemorySegment function, FFIType... arguments) {
        this.function = function.address();
        this.argumentCount = arguments.length;

        PointerBuffer types = MemoryUtil.memAllocPointer(arguments.length);
        for (FFIType argument : arguments) {
            types.put(argument);
        }
        int status = LibFFI.ffi_prep_cif(this.signature, LibFFI.FFI_DEFAULT_ABI, LibFFI.ffi_type_sint32,
                types.flip());
        if (status != LibFFI.FFI_OK) {
            throw new IllegalStateException("libffi doesn't take the arguments: ffi_prep_cif returned " + status);
        }
    }

    int invoke(long... arguments) {
        if (arguments.length != this.argumentCount) {
            throw new AssertionError(arguments.length + " arguments for a function with " + this.argumentCount);
        }

        return CompletableFuture.supplyAsync(() -> this.call(arguments),
                call -> Thread.ofPlatform().name("NGX").stackSize(STACK_BYTES).start(call)).join();
    }

    private int call(long[] arguments) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // libffi reads an int from the first four bytes of its argument, the lower ones of the long.
            LongBuffer values = stack.longs(arguments);
            PointerBuffer pointers = stack.mallocPointer(arguments.length);
            for (int i = 0; i < arguments.length; i++) {
                pointers.put(i, MemoryUtil.memAddress(values, i));
            }

            // It widens what the function returns to the size of a register.
            LongBuffer result = stack.mallocLong(1);
            LibFFI.nffi_call(this.signature.address(), this.function, MemoryUtil.memAddress(result),
                    pointers.address());
            return (int) result.get(0);
        }
    }
}
