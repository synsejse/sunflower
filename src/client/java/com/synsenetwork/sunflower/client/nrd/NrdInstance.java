package com.synsenetwork.sunflower.client.nrd;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/** An {@code nrd::Instance}: says which pipelines and images a denoiser needs, and what to dispatch each frame. */
final class NrdInstance implements AutoCloseable {
    /** {@code nrd::InstanceDesc} */
    private static final long DESC_BYTES = 112;
    private static final long CONSTANTS_SPACE = 0;
    private static final long RESOURCES_SPACE = 4;
    private static final long MAX_CONSTANT_BYTES = 20;
    private static final long SAMPLERS = 24;
    private static final long SAMPLER_COUNT = 32;
    private static final long PIPELINES = 48;
    private static final long PIPELINE_COUNT = 56;
    private static final long PERMANENT_POOL = 64;
    private static final long PERMANENT_POOL_SIZE = 72;
    private static final long TRANSIENT_POOL = 80;
    private static final long TRANSIENT_POOL_SIZE = 88;
    private static final long MAX_TEXTURES = 92;
    private static final long MAX_STORAGE_TEXTURES = 96;
    private static final long MAX_DISPATCHES = 108;

    /** {@code nrd::PipelineDesc} */
    private static final long PIPELINE_BYTES = 320;
    private static final long PIPELINE_SPIRV = 32;
    private static final long PIPELINE_SPIRV_BYTES = 40;
    private static final long PIPELINE_NAME = 61;

    /** {@code nrd::TextureDesc} */
    private static final long TEXTURE_BYTES = 8;
    private static final long TEXTURE_DOWNSAMPLE_FACTOR = 4;

    /** {@code nrd::DispatchDesc} */
    private static final long DISPATCH_BYTES = 56;
    private static final long DISPATCH_RESOURCES = 16;
    private static final long DISPATCH_RESOURCE_COUNT = 24;
    private static final long DISPATCH_CONSTANTS = 32;
    private static final long DISPATCH_CONSTANT_BYTES = 40;
    private static final long DISPATCH_PIPELINE = 46;
    private static final long DISPATCH_GROUPS_X = 48;
    private static final long DISPATCH_GROUPS_Y = 50;

    /** {@code nrd::ResourceDesc}, whose first member is 0 for textures to sample and 1 for those to store to. */
    private static final long RESOURCE_BYTES = 12;
    private static final long RESOURCE_TYPE = 4;
    private static final long RESOURCE_POOL_INDEX = 8;

    private static final NrdResource[] RESOURCE_TYPES = NrdResource.values();

    /** @param spirv owned by the library */
    record Pipeline(String name, MemorySegment spirv) {
    }

    /** @param format an {@code nrd::Format} */
    record PoolTexture(int format, int downsampleFactor) {
    }

    /** @param poolIndex which image of the pool, if {@code type} is one */
    record Resource(boolean isStorage, NrdResource type, int poolIndex) {
    }

    /**
     * @param resources first those to sample, then those to store to, each kind in the order of its bindings
     * @param constants owned by the instance, valid until its next {@link #dispatches}
     */
    record Dispatch(int pipeline, List<Resource> resources, MemorySegment constants, int groupsX, int groupsY) {
    }

    private final NrdLibrary library;
    private final MemorySegment handle;
    final int maxConstantBytes;
    final int maxTextures;
    final int maxStorageTextures;
    /** In a frame. */
    final int maxDispatches;
    /** {@code nrd::Sampler} values. */
    final int[] samplers;
    final List<Pipeline> pipelines;
    final List<PoolTexture> permanentPool;
    final List<PoolTexture> transientPool;
    private boolean closed;

    NrdInstance(NrdLibrary library, NrdMethod method) {
        this.library = library;
        this.handle = library.createInstance(method);

        MemorySegment desc = library.instanceDesc(this.handle, DESC_BYTES);
        if (desc.get(JAVA_INT, CONSTANTS_SPACE) != 0 || desc.get(JAVA_INT, RESOURCES_SPACE) != 0) {
            throw new IllegalStateException("NRD was built with more than one register space");
        }

        this.maxConstantBytes = desc.get(JAVA_INT, MAX_CONSTANT_BYTES);
        this.maxTextures = desc.get(JAVA_INT, MAX_TEXTURES);
        this.maxStorageTextures = desc.get(JAVA_INT, MAX_STORAGE_TEXTURES);
        this.maxDispatches = desc.get(JAVA_INT, MAX_DISPATCHES);
        this.samplers = desc.get(ADDRESS, SAMPLERS)
                .reinterpret((long) desc.get(JAVA_INT, SAMPLER_COUNT) * Integer.BYTES).toArray(JAVA_INT);
        this.pipelines = this.array(desc, PIPELINES, PIPELINE_COUNT, PIPELINE_BYTES).map(pipeline -> new Pipeline(
                pipeline.getString(PIPELINE_NAME),
                pipeline.get(ADDRESS, PIPELINE_SPIRV).reinterpret(pipeline.get(JAVA_LONG, PIPELINE_SPIRV_BYTES))))
                .toList();
        this.permanentPool = this.pool(desc, PERMANENT_POOL, PERMANENT_POOL_SIZE);
        this.transientPool = this.pool(desc, TRANSIENT_POOL, TRANSIENT_POOL_SIZE);
    }

    /** What to run this frame, in order. */
    List<Dispatch> dispatches(NrdFrame frame, RelaxSettings settings, int width, int height) {
        NrdLibrary.Dispatches dispatches;
        try (Arena arena = Arena.ofConfined()) {
            dispatches = this.library.dispatches(
                    this.handle, frame.write(arena, width, height), settings.write(arena), DISPATCH_BYTES);
        }

        List<Dispatch> result = new ArrayList<>(dispatches.count());
        for (int i = 0; i < dispatches.count(); i++) {
            MemorySegment desc = dispatches.array().asSlice(i * DISPATCH_BYTES, DISPATCH_BYTES);
            var resources = this.array(desc, DISPATCH_RESOURCES, DISPATCH_RESOURCE_COUNT, RESOURCE_BYTES)
                    .map(resource -> new Resource(
                            resource.get(JAVA_INT, 0) != 0,
                            RESOURCE_TYPES[resource.get(JAVA_INT, RESOURCE_TYPE)],
                            resource.get(JAVA_SHORT, RESOURCE_POOL_INDEX)))
                    .toList();
            result.add(new Dispatch(
                    desc.get(JAVA_SHORT, DISPATCH_PIPELINE),
                    resources,
                    desc.get(ADDRESS, DISPATCH_CONSTANTS).reinterpret(desc.get(JAVA_INT, DISPATCH_CONSTANT_BYTES)),
                    desc.get(JAVA_SHORT, DISPATCH_GROUPS_X),
                    desc.get(JAVA_SHORT, DISPATCH_GROUPS_Y)));
        }
        return result;
    }

    private List<PoolTexture> pool(MemorySegment desc, long pointerOffset, long countOffset) {
        return this.array(desc, pointerOffset, countOffset, TEXTURE_BYTES).map(texture -> new PoolTexture(
                texture.get(JAVA_INT, 0), texture.get(JAVA_SHORT, TEXTURE_DOWNSAMPLE_FACTOR))).toList();
    }

    /** The structs of an array that {@code desc} holds a pointer and a count of. */
    private Stream<MemorySegment> array(MemorySegment desc, long pointerOffset, long countOffset, long elementBytes) {
        int count = desc.get(JAVA_INT, countOffset);
        MemorySegment array = desc.get(ADDRESS, pointerOffset).reinterpret(count * elementBytes);
        return IntStream.range(0, count).mapToObj(i -> array.asSlice(i * elementBytes, elementBytes));
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.library.destroyInstance(this.handle);
    }
}
