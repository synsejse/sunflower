package com.synsenetwork.sunflower.client.nrd;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

/** What one kind of denoiser wants to know each frame. {@link NrdMethod} says which takes which. */
public sealed interface NrdSettings permits NrdReblurSettings, NrdRelaxSettings, NrdSigmaSettings {
    /** The struct that {@code NRDSettings.h} has for it. */
    MemorySegment write(Arena arena);
}
