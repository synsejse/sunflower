package com.synsenetwork.sunflower.client.scene.section;

import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * The finished mesh of a section that waits for its upload at the end of the frame. Vanilla loses sight of it, and puts
 * it to use then even if the section has moved or got a newer mesh in the meantime, which leaves pieces of a landscape
 * floating in the sky after a teleport. The lock of the section dispatcher guards all of this. Times are those of
 * {@code Util.getNanos}.
 */
public final class StagedSectionMesh {
    private final Consumer<SectionMesh> release;
    private @Nullable CompiledSectionMesh mesh;
    /** Meshes that were begun earlier have no place here. */
    private long newestNs;

    public StagedSectionMesh(Consumer<SectionMesh> release) {
        this.release = release;
    }

    /** Before each of its layers is staged. Released ones have none, so that vanilla then does nothing. */
    public void stage(CompiledSectionMesh mesh) {
        if (mesh == this.mesh) {
            return;
        }

        if (this.outdate(mesh.getCompileTaskStartTime())) {
            this.mesh = mesh;
        } else {
            this.release.accept(mesh);
        }
    }

    /** Drops what was begun before then. Returns false if there is something newer, or the section has moved since. */
    public boolean outdate(long startedNs) {
        if (startedNs < this.newestNs) {
            return false;
        }

        this.newestNs = startedNs;
        if (this.mesh != null) {
            this.release.accept(this.mesh);
            this.mesh = null;
        }
        return true;
    }

    public void meshSet(SectionMesh mesh) {
        if (mesh == this.mesh) {
            this.mesh = null;
        }
    }

    /** Implemented on vanilla's sections. */
    public interface Holder {
        /** The same as {@link #outdate}, with the lock. */
        boolean sunflower$outdateMeshes(long startedNs);
    }
}
