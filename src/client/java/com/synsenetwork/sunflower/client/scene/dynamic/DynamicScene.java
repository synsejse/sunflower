package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.synsenetwork.sunflower.client.data.EntityEffects.Glint;
import com.synsenetwork.sunflower.client.data.GeometryFlags;
import com.synsenetwork.sunflower.client.data.InstanceMask;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.mixin.client.renderer.blockentity.state.BlockEntityRenderStateAccessor;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.model.Model;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything that isn't section terrain: entities, block entities, moving blocks and particles. Vanilla submits them
 * anew each frame; this captures the triangles, remembers where each object's vertices were a frame ago, and builds
 * them into BLASes. Render thread only.
 */
public final class DynamicScene implements AutoCloseable {
    /** Marks objects without an identity that lasts over frames. */
    private static final long UNTRACKED = 0;
    /**
     * Keeps block positions apart from entity ids. It is the sign bit of a packed position's x: setting it moves a
     * block 2^25 blocks west, beyond the world border, so no two blocks share a key either.
     */
    private static final long BLOCK_ENTITY_BIT = 1L << 63;
    /** Beyond all entity ids, which have 32 bits. */
    private static final long HAND_KEY = 1L << 32;
    /**
     * Distance in blocks between layers that vanilla draws over each other in the same place, where rays would hit an
     * arbitrary one. Enough for floats within entity distance and too little to see.
     */
    private static final float LAYER_SPACING = 1.5e-4f;
    /** The same for hands, which are so close and small that this much would open gaps between the sides of an item. */
    private static final float HAND_LAYER_SPACING = 1e-5f;

    /** Snapshot of the last frame's dynamic geometry and the bytes behind it that only the GPU uses. */
    public record Stats(int objectCount, long triangleCount, long structureBytes, long scratchBytes) {
    }

    /** An object's slice of a frame's mesh. {@code origin} is in world space. */
    private record TrackedObject(int firstVertex, int vertexCount, Vec3 origin) {
    }

    /** What one model of the current object added to the mesh, and where its origin was. */
    private record ModelPass(Model<?> model, float x, float y, float z, int firstVertex, int endVertex) {
        boolean isOf(Model<?> model, Matrix4f pose) {
            return this.model == model && this.x == pose.m30() && this.y == pose.m31() && this.z == pose.m32();
        }
    }

    private final List<ModelPass> modelPasses = new ArrayList<>();

    private final MaterialClassifier classifier;
    private final DynamicMaterials materials;
    private final DynamicBlasBuilder blasBuilder;
    private final DynamicVertexConsumer consumer = new DynamicVertexConsumer();
    private final EntityExtraction entities = new EntityExtraction();

    private final DynamicMesh mesh = new DynamicMesh();
    private Long2ObjectMap<TrackedObject> objects = new Long2ObjectOpenHashMap<>();
    private Long2ObjectMap<TrackedObject> previousObjects = new Long2ObjectOpenHashMap<>();
    /** FrameUniforms keeps the matching previous matrices; SunflowerRenderer.resetHistory clears both. */
    private Vec3 camera;
    private Vec3 cameraOffset;

    private Object particleFrame = new Object();
    private @Nullable Object previousParticleFrame;
    private long firstPersonKey;
    private long objectKey = UNTRACKED;
    private Vec3 objectOrigin = Vec3.ZERO;
    private int objectFirstVertex;
    /** Vanilla draws nothing of the current object, but light meets it. */
    private boolean outOfView;
    /** Where to put each hand vertex as it is captured, {@code null} for anything else. */
    private @Nullable HandPlacement handPlacement;
    /** What the current object is made of. */
    private SurfaceMaterial objectSurface = SurfaceMaterial.UNKNOWN;
    private List<DynamicBlas> blases = List.of();
    private boolean closed;

    public DynamicScene(Gpu gpu, TextureTable textures, MaterialClassifier classifier) {
        this.classifier = classifier;
        this.materials = new DynamicMaterials(textures, classifier);
        this.blasBuilder = new DynamicBlasBuilder(gpu);
    }

    /**
     * Starts over with a frame that is seen from {@code camera}. The texture table must have begun its frame.
     *
     * @param viewer the entity whose eyes the camera looks through, or {@code null} outside first person
     */
    public void beginFrame(Vec3 camera, @Nullable Entity viewer) {
        this.firstPersonKey = viewer != null ? Integer.toUnsignedLong(viewer.getId()) : UNTRACKED;
        this.mesh.beginFrame();
        this.previousParticleFrame = this.particleFrame;
        this.particleFrame = new Object();

        Long2ObjectMap<TrackedObject> oldestObjects = this.previousObjects;
        this.previousObjects = this.objects;
        this.objects = oldestObjects;
        this.objects.clear();

        this.cameraOffset = this.camera == null ? Vec3.ZERO : camera.subtract(this.camera);
        this.camera = camera;
        this.objectFirstVertex = 0;
        this.modelPasses.clear();
        this.materials.beginFrame();
    }

    /** Returns a collector that captures geometry and passes what isn't ray traced on to {@code vanilla}. */
    public DynamicCaptureCollector collector(SubmitNodeCollector vanilla) {
        return new DynamicCaptureCollector(this, vanilla);
    }

    /** Entities in view go to vanilla's list. The others stay here until submission. */
    public EntityExtraction entities() {
        return this.entities;
    }

    /** Each layer owns its motion. Finish its vertices without treating them as one moving object. */
    void captureParticles(QuadParticleRenderState particles, int order) {
        this.endObject();
        ParticleMotion.Batch batch = ((ParticleMotion.Holder) particles).sunflower$particleBatch();
        for (SingleQuadParticle.Layer layer : particles.layers()) {
            VertexConsumer target = this.consumer(this.materials.of(layer), order);
            if (target == null) {
                continue;
            }

            int first = this.mesh.vertexCount();
            particles.buildLayer(layer, target);
            this.objectFirstVertex = this.completeVertices();
            batch.apply(layer, this.mesh, first, this.previousParticleFrame, this.particleFrame, this.cameraOffset);
        }
    }

    /** All geometry up to {@link #endObject} belongs to this entity. */
    public void beginEntity(EntityRenderState state) {
        DynamicEntityTag tag = (DynamicEntityTag) state;
        this.beginObject(Integer.toUnsignedLong(tag.sunflower$entityId()), new Vec3(state.x, state.y, state.z));
        this.outOfView = tag.sunflower$isOutOfView();
        this.objectSurface = this.classifier.entity(state.entityType);
    }

    /** All geometry up to {@link #endObject} belongs to this block entity. */
    public void beginBlockEntity(BlockEntityRenderState state) {
        this.beginObject(BLOCK_ENTITY_BIT | state.blockPos.asLong(), Vec3.atLowerCornerOf(state.blockPos));
        this.outOfView = ((OutOfViewTag) state).sunflower$isOutOfView();
        this.objectSurface = this.classifier.blockEntity(
                ((BlockEntityRenderStateAccessor) state).sunflower$blockState());
    }

    /**
     * All geometry up to {@link #endObject} is the player's own hands, as the camera sees them.
     *
     * @param placement takes the captured positions to where they belong
     */
    public void beginHand(HandPlacement placement) {
        // Wherever the camera goes, they go too.
        this.beginObject(HAND_KEY, this.camera);
        this.handPlacement = placement;
    }

    private void beginObject(long key, Vec3 origin) {
        this.endObject();
        this.objectKey = key;
        this.objectOrigin = origin;
    }

    /** Completes the current object's vertices with their previous positions. Geometry after it is untracked. */
    public void endObject() {
        this.consumer.end();
        this.modelPasses.clear();
        int firstVertex = this.objectFirstVertex;
        int vertexCount = this.mesh.vertexCount() - firstVertex;
        long key = this.objectKey;
        this.objectFirstVertex = this.mesh.vertexCount();
        this.objectKey = UNTRACKED;
        this.outOfView = false;
        this.handPlacement = null;
        this.objectSurface = SurfaceMaterial.UNKNOWN;
        if (vertexCount == 0) {
            return;
        }

        if (key != UNTRACKED) {
            this.objects.put(key, new TrackedObject(firstVertex, vertexCount, this.objectOrigin));
        }
        // All the object's buckets share its hand and out-of-view flags.
        if (!this.mesh.currentBucket().needsMotion()) {
            return;
        }

        TrackedObject previous = key != UNTRACKED ? this.previousObjects.get(key) : null;
        if (previous != null && previous.vertexCount == vertexCount) {
            this.mesh.copyPreviousPositions(firstVertex, vertexCount, previous.firstVertex);
            return;
        }

        // New, or put on armour, say: no vertex has a counterpart, so follow the object as a whole.
        Vec3 offset = this.cameraOffset;
        if (previous != null) {
            offset = offset.subtract(this.objectOrigin.subtract(previous.origin));
        }
        this.mesh.offsetPreviousPositions(firstVertex, vertexCount, offset);
    }

    /** How many vertices this frame has so far. What {@link #consumer} returned last is complete after this. */
    int completeVertices() {
        this.consumer.end();
        return this.mesh.vertexCount();
    }

    /** Remembers which vertices a model added, from {@code firstVertex} up to the last one. */
    void endModel(Model<?> model, Matrix4f pose, int firstVertex) {
        this.modelPasses.add(new ModelPass(model, pose.m30(), pose.m31(), pose.m32(), firstVertex,
                this.completeVertices()));
    }

    /**
     * Vanilla draws some glints in a pass of their own over a model that this object already has. It may have more of
     * them, such as a shield in the other hand.
     */
    void addGlint(Model<?> model, Matrix4f pose, Glint glint) {
        for (ModelPass pass : this.modelPasses) {
            if (pass.isOf(model, pose)) {
                this.consumer.addGlint(this.mesh, pass.firstVertex, pass.endVertex, glint);
            }
        }
    }

    /** Vanilla would draw the text and the outlines of what is out of view over the picture. */
    boolean skipsOverlays() {
        return this.outOfView;
    }

    boolean isHand() {
        return this.handPlacement != null;
    }

    DynamicMaterials materials() {
        return this.materials;
    }

    MaterialClassifier classifier() {
        return this.classifier;
    }

    /** The same for geometry that is made of what the current object is, unless its texture says otherwise. */
    VertexConsumer consumer(DynamicMaterial material, int layer) {
        boolean isKnown = material != null && material.surface() != SurfaceMaterial.UNKNOWN;
        return this.consumer(material, layer, isKnown ? material.surface() : this.objectSurface);
    }

    /**
     * Returns where to write geometry of this material, or {@code null} if no ray would ever see it. Only valid until
     * the next call.
     *
     * @param layer   how many coplanar layers the geometry lies on top of
     * @param surface what it is made of
     */
    VertexConsumer consumer(DynamicMaterial material, int layer, SurfaceMaterial surface) {
        if (material == null || this.outOfView && !material.castsShadow()) {
            return null;
        }

        float spacing = this.isHand() ? HAND_LAYER_SPACING : LAYER_SPACING;
        // Of what comes at the same time, vanilla draws first what doesn't blend.
        float height = Math.max(layer, 0) + (material.layer() == ChunkSectionLayer.TRANSLUCENT ? 0.5f : 0);
        this.consumer.begin(this.mesh, material, height * spacing, this.handPlacement);

        int mask = material.castsShadow() ? InstanceMask.OPAQUE : InstanceMask.TRANSLUCENT;
        int flags = material.castsShadow() ? material.flags() : material.flags() | GeometryFlags.SHADOWLESS;
        if (this.outOfView) {
            mask = this.objectKey == this.firstPersonKey ? InstanceMask.FIRST_PERSON : InstanceMask.OUT_OF_VIEW;
        } else if (this.isHand()) {
            mask = material.layer() == ChunkSectionLayer.TRANSLUCENT
                    ? InstanceMask.HAND_TRANSLUCENT : InstanceMask.HAND;
            flags |= GeometryFlags.HAND;
        }
        this.mesh.selectBucket(new DynamicMesh.Bucket(mask, material.textureIndex(), material.layer(), flags,
                surface));
        return this.consumer;
    }

    /** Builds the captured frame's BLASes. */
    public void build(GpuCommands commands) {
        this.endObject();
        this.blases = this.blasBuilder.build(commands, this.mesh);
    }

    /** This frame's BLASes after {@link #build}, at most two per instance mask. */
    public List<DynamicBlas> blases() {
        return this.blases;
    }

    public Stats stats() {
        DynamicBlasBuilder.Stats blas = this.blasBuilder.stats();
        return new Stats(this.objects.size(), blas.triangleCount(), blas.structureBytes(), blas.scratchBytes());
    }

    /** Forgets all objects, whose ids mean something else in the next world. */
    public void clear() {
        this.mesh.clear();
        this.materials.clear();
        this.particleFrame = new Object();
        this.previousParticleFrame = null;
        this.objects.clear();
        this.previousObjects.clear();
        this.entities.clear();
        this.blases = List.of();
        this.objectFirstVertex = 0;
        this.camera = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.clear();
        this.blasBuilder.close();
    }
}
