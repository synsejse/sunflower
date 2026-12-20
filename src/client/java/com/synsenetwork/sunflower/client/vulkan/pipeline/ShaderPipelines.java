package com.synsenetwork.sunflower.client.vulkan.pipeline;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Every pipeline made from one of our shaders, with the SPIR-V that it was made from, so that reloading the shaders
 * only rebuilds the pipelines whose file has changed. Layouts and descriptors stay as they are, which is why a reload
 * can't take a shader with other bindings or push constants. A worker compiles the replacements, and the render thread
 * swaps in all of them between two frames, or none if one has failed.
 *
 * <p>The pipelines that the renderer registers at startup are compiled on workers too, beside Minecraft's loading
 * screen, so that the render thread keeps drawing it. A pipeline's first use waits for its own.
 *
 * <p>Render thread only. The workers get their own list of the pipelines, and only read what a reload leaves alone
 * until {@link #poll} has taken its result.
 */
public final class ShaderPipelines {
    private static final String SHADER_RESOURCE_ROOT = "/assets/sunflower/shaders/";
    /** Set by Gradle in development, for reloading without a restart. */
    private static final @Nullable String SHADER_DIR = System.getProperty("sunflower.shaderDir");
    private static final int SPIRV_MAGIC = 0x07230203;
    private static final int SPIRV_HEADER_BYTES = 5 * Integer.BYTES;
    private static final double NANOS_PER_MILLISECOND = 1e6;

    private final SunflowerVulkanContext ctx;
    private final List<Pipeline> pipelines = new ArrayList<>();
    /** The compiles that {@link #register} started, in the order of registering. */
    private final List<CompletableFuture<Long>> compiles = new ArrayList<>();
    /** Of {@link #compiles}. Any thread. */
    private final AtomicInteger compiledCount = new AtomicInteger();
    /** When the first of {@link #compiles} started, as {@link System#nanoTime}. */
    private long firstCompileNanos;
    /** The reload that is under way. Its result is {@code null} if a shader has failed to load or compile. */
    private @Nullable CompletableFuture<@Nullable List<Replacement>> reload;
    private @Nullable Consumer<Boolean> whenReloaded;

    private record Replacement(Pipeline pipeline, byte[] spirv, long handle) {
    }

    public ShaderPipelines(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /**
     * Takes over the layout, also if this fails.
     *
     * @param shader     as in {@code src/client/shaders/<shader>.slang}
     * @param compiler   makes a pipeline with the layout from the code, on a worker unless {@code onFirstUse} is set
     * @param onFirstUse whether to leave compiling to the first frame that needs the pipeline instead of starting now
     * @throws RuntimeException if the shader fails to load. Compiling fails at the pipeline's first use.
     */
    public Pipeline register(String shader, long layout, ToLongFunction<ShaderCode> compiler, boolean onFirstUse) {
        try {
            ShaderPipelines.Pipeline pipeline = new Pipeline(shader, layout, compiler, this.read(shader));
            if (!onFirstUse) {
                byte[] spirv = pipeline.spirv;
                if (this.compiles.isEmpty()) {
                    this.firstCompileNanos = System.nanoTime();
                }
                pipeline.compiling = CompletableFuture.supplyAsync(() -> pipeline.compile(spirv))
                        .whenComplete((handle, failure) -> this.compiledCount.incrementAndGet());
                this.compiles.add(pipeline.compiling);
            }

            this.pipelines.add(pipeline);
            return pipeline;
        } catch (RuntimeException e) {
            this.ctx.queuePipelineForDestroy(VK12.VK_NULL_HANDLE, layout);
            throw e;
        }
    }

    /** How many pipelines {@link #register} has started to compile. */
    public int compileCount() {
        return this.compiles.size();
    }

    /** How many of those are done, also if they failed. Any thread. */
    public int compiledCount() {
        return this.compiledCount.get();
    }

    /**
     * Done once every compile that {@link #register} has started so far is, and logs how long they took. It never
     * fails: a pipeline that hasn't compiled fails at its first use.
     */
    public CompletableFuture<Void> compiled() {
        long start = this.firstCompileNanos;
        int count = this.compiles.size();
        return CompletableFuture.allOf(this.compiles.toArray(CompletableFuture[]::new))
                .handle((done, failure) -> {
                    Sunflower.LOGGER.info("Compiled {} pipelines on workers in {} ms", count,
                            String.format(Locale.ROOT, "%.1f", (System.nanoTime() - start) / NANOS_PER_MILLISECOND));
                    this.ctx.pipelineCache.logTotals();
                    return null;
                });
    }

    /** Starts picking up recompiled shaders, unless that is under way. */
    public void reload(Consumer<Boolean> whenReloaded) {
        if (this.reload != null) {
            return;
        }

        List<Pipeline> current = List.copyOf(this.pipelines);
        this.whenReloaded = whenReloaded;
        this.reload = CompletableFuture.supplyAsync(() -> this.compileChanged(current));
    }

    /** Swaps in what a reload has compiled once it is done, and tells whoever started it whether it worked. */
    public void poll() {
        if (this.reload == null || !this.reload.isDone()) {
            return;
        }

        Consumer<Boolean> whenReloaded = this.whenReloaded;
        whenReloaded.accept(this.finishReload());
    }

    /** On the worker. */
    private @Nullable List<Replacement> compileChanged(List<Pipeline> current) {
        List<ShaderPipelines.Replacement> replacements = new ArrayList<>();
        try {
            for (Pipeline pipeline : current) {
                byte[] spirv = this.read(pipeline.shader);
                if (!Arrays.equals(spirv, pipeline.spirv)) {
                    replacements.add(new Replacement(pipeline, spirv, pipeline.compile(spirv)));
                }
            }
            return replacements;
        } catch (RuntimeException e) {
            for (Replacement replacement : replacements) {
                VK12.vkDestroyPipeline(this.ctx.vkDevice(), replacement.handle, null);
            }
            Sunflower.LOGGER.error("Keeping the current shaders", e);
            return null;
        }
    }

    /** Waits for the worker. Frames in flight may still use the pipelines that are replaced. */
    private boolean finishReload() {
        List<Replacement> replacements = this.reload.join();
        this.reload = null;
        this.whenReloaded = null;
        if (replacements == null) {
            return false;
        }

        for (Replacement replacement : replacements) {
            Pipeline pipeline = replacement.pipeline;
            pipeline.finishCompiling();
            long replaced = pipeline.handle;
            pipeline.handle = replacement.handle;
            pipeline.spirv = replacement.spirv;
            if (replaced != VK12.VK_NULL_HANDLE) {
                this.ctx.queueForDestroy(() -> VK12.vkDestroyPipeline(this.ctx.vkDevice(), replaced, null));
            }
        }
        Sunflower.LOGGER.info("Reloaded {} changed pipelines", replacements.size());
        return true;
    }

    private byte[] read(String shader) {
        String fileName = shader + ".spv";
        byte[] spirv;
        try {
            Path onDisk = SHADER_DIR != null ? Path.of(SHADER_DIR, fileName) : null;
            if (onDisk != null && Files.exists(onDisk)) {
                spirv = Files.readAllBytes(onDisk);
            } else {
                try (InputStream in = ShaderPipelines.class.getResourceAsStream(SHADER_RESOURCE_ROOT + fileName)) {
                    if (in == null) {
                        throw new IOException("No compiled shader " + fileName);
                    }
                    spirv = in.readAllBytes();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        // A file that slangc is still writing must not replace a pipeline that works.
        if (spirv.length <= SPIRV_HEADER_BYTES || spirv.length % Integer.BYTES != 0
                || ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN).getInt() != SPIRV_MAGIC) {
            throw new IllegalArgumentException("No SPIR-V in " + fileName);
        }
        return spirv;
    }

    /** One pipeline and its layout. The handle changes with a reload, so ask for it at every bind. */
    public final class Pipeline implements AutoCloseable {
        private final String shader;
        private final long layout;
        private final ToLongFunction<ShaderCode> compiler;
        private byte[] spirv;
        private long handle;
        /** The compile that {@link #register} started, until {@link #handle} or another step has taken its result. */
        private @Nullable CompletableFuture<Long> compiling;

        private Pipeline(String shader, long layout, ToLongFunction<ShaderCode> compiler, byte[] spirv) {
            this.shader = shader;
            this.layout = layout;
            this.compiler = compiler;
            this.spirv = spirv;
        }

        private long compile(byte[] spirv) {
            try (ShaderCode code = new ShaderCode(spirv)) {
                return this.compiler.applyAsLong(code);
            }
        }

        /** Waits for its compile if that is still running, or compiles it first if nothing has used it yet. */
        public long handle() {
            if (this.compiling != null) {
                CompletableFuture<Long> compiling = this.compiling;
                this.compiling = null;
                try {
                    this.handle = compiling.join();
                } catch (CompletionException e) {
                    // The worker's exception names the shader.
                    if (e.getCause() instanceof RuntimeException cause) {
                        throw cause;
                    }
                    throw e;
                }
            }
            if (this.handle == VK12.VK_NULL_HANDLE) {
                this.handle = this.compile(this.spirv);
            }
            return this.handle;
        }

        /** Takes what its compile made, if one was running: a reload replaces it, or closing destroys it. */
        private void finishCompiling() {
            if (this.compiling == null) {
                return;
            }

            this.handle = this.compiling.exceptionally(failure -> VK12.VK_NULL_HANDLE).join();
            this.compiling = null;
        }

        @Override
        public void close() {
            if (!ShaderPipelines.this.pipelines.remove(this)) {
                return;
            }

            // The workers compile against the layout.
            if (ShaderPipelines.this.reload != null) {
                ShaderPipelines.this.finishReload();
            }
            this.finishCompiling();
            ShaderPipelines.this.ctx.queuePipelineForDestroy(this.handle, this.layout);
        }
    }
}
