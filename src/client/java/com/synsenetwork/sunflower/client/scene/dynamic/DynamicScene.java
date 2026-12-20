package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.synsenetwork.sunflower.client.mixin.client.renderer.blockentity.state.BlockEntityRenderStateAccessor;
import com.synsenetwork.sunflower.client.scene.GeometryFlags;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.model.Model;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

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

    /** Snapshot of the last frame's dynamic geometry and the GPU bytes behind it. */
    public record Stats(int objectCount, long triangleCount, long structureBytes, long geometryBytes,
                        long scratchBytes) {
        public long totalBytes() {
            return this.structureBytes + this.geometryBytes + this.scratchBytes;
        }
    }

    /** An object's slice of a frame's mesh. {@code origin} is in world space. */
    private record TrackedObject(int firstVertex, int vertexCount, Vec3 origin) {
    }

    /** What one model of the current object added to the mesh. */
    private record ModelPass(Model<?> model, int firstVertex, int endVertex) {
    }

    private final List<ModelPass> modelPasses = new ArrayList<>();

    private final MaterialClassifier classifier;
    private final DynamicMaterials materials;
    private final DynamicBlasBuilder blasBuilder;
    private final DynamicVertexConsumer consumer = new DynamicVertexConsumer();
    /** Entities that vanilla does not draw but that still cast a shadow. */
    private final List<EntityRenderState> hiddenShadowCasters = new ArrayList<>();

    private final DynamicMesh mesh = new DynamicMesh();
    private Long2ObjectMap<TrackedObject> objects = new Long2ObjectOpenHashMap<>();
    private Long2ObjectMap<TrackedObject> previousObjects = new Long2ObjectOpenHashMap<>();
    /** FrameUniforms keeps the matching previous matrices; SunflowerRenderer.resetHistory clears both. */
    private Vec3 camera;
    private Vec3 previousCamera;

    private Object particleFrame = new Object();
    private @Nullable Object previousParticleFrame;
    private long objectKey = UNTRACKED;
    private Vec3 objectOrigin = Vec3.ZERO;
    private int objectFirstVertex;
    private boolean shadowOnly;
    /** Where to move the hand after it was captured, {@code null} for anything else. */
    private @Nullable Matrix4fc handPlacement;
    /** Whether everything that rays see has been captured already. */
    private boolean overlaysOnly;
    /** What the current object is made of. */
    private SurfaceMaterial objectSurface = SurfaceMaterial.UNKNOWN;
    private List<DynamicBlas> blases = List.of();
    private boolean closed;

    public DynamicScene(SunflowerVulkanContext ctx, TextureTable textures, MaterialClassifier classifier) {
        this.classifier = classifier;
        this.materials = new DynamicMaterials(textures, classifier);
        this.blasBuilder = new DynamicBlasBuilder(ctx);
    }

    /** Starts over with a frame that is seen from {@code camera}. The texture table must have begun its frame. */
    public void beginFrame(Vec3 camera) {
        this.mesh.beginFrame();
        this.previousParticleFrame = this.particleFrame;
        this.particleFrame = new Object();

        Long2ObjectMap<TrackedObject> oldestObjects = this.previousObjects;
        this.previousObjects = this.objects;
        this.objects = oldestObjects;
        this.objects.clear();

        this.previousCamera = this.camera != null ? this.camera : camera;
        this.camera = camera;
        this.objectFirstVertex = 0;
        this.overlaysOnly = false;
        this.modelPasses.clear();
        this.materials.beginFrame();
    }

    /** Returns a collector that captures geometry and passes what isn't ray traced on to {@code vanilla}. */
    public DynamicCaptureCollector collector(SubmitNodeCollector vanilla) {
        return new DynamicCaptureCollector(this, vanilla);
    }

    /** Returns a collector that only passes on what isn't ray traced, for the rest of this frame. */
    public DynamicCaptureCollector overlayCollector(SubmitNodeCollector vanilla) {
        this.overlaysOnly = true;
        return new DynamicCaptureCollector(this, vanilla);
    }

    /** Entities to submit on top of vanilla's, collected anew while vanilla extracts a frame. */
    public List<EntityRenderState> hiddenShadowCasters() {
        return this.hiddenShadowCasters;
    }

    /** Start with camera motion for the whole layer, then replace it where a particle had a previous quad. */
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
            this.endObject();
            batch.apply(layer, this.mesh, first, this.previousParticleFrame, this.particleFrame);
        }
    }

    /** All geometry up to {@link #endObject} belongs to this entity. */
    public void beginEntity(EntityRenderState state) {
        DynamicEntityTag tag = (DynamicEntityTag) state;
        this.beginObject(Integer.toUnsignedLong(tag.sunflower$entityId()), new Vec3(state.x, state.y, state.z));
        this.shadowOnly = tag.sunflower$shadowOnly();
        this.objectSurface = this.classifier.entity(state.entityType);
    }

    /** All geometry up to {@link #endObject} belongs to this block entity. */
    public void beginBlockEntity(BlockEntityRenderState state) {
        this.beginObject(BLOCK_ENTITY_BIT | state.blockPos.asLong(), Vec3.atLowerCornerOf(state.blockPos));
        this.objectSurface = this.classifier.blockEntity(
                ((BlockEntityRenderStateAccessor) state).sunflower$blockState());
    }

    /**
     * All geometry up to {@link #endObject} is the player's own hands, as the camera sees them. Overlays are left out.
     *
     * @param placement takes the captured positions to where they belong
     */
    public void beginHand(Matrix4fc placement) {
        // Wherever the camera goes, they go too.
        this.beginObject(HAND_KEY, this.camera);
        this.handPlacement = placement;
    }

    /**
     * Where the hands of this frame show up on a display of this size, which sees them through {@code worldToClip}.
     * {@code null} without any. Only once their object has ended.
     */
    public @Nullable HandArea handArea(Matrix4fc worldToClip, int width, int height) {
        TrackedObject hands = this.objects.get(HAND_KEY);
        return hands == null
                ? null
                : this.mesh.screenArea(hands.firstVertex, hands.vertexCount, worldToClip, width, height);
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
        if (this.handPlacement != null) {
            this.mesh.transformPositions(firstVertex, vertexCount, this.handPlacement);
        }

        this.objectFirstVertex = this.mesh.vertexCount();
        this.objectKey = UNTRACKED;
        this.shadowOnly = false;
        this.handPlacement = null;
        this.objectSurface = SurfaceMaterial.UNKNOWN;
        if (vertexCount == 0) {
            return;
        }

        TrackedObject previous = key != UNTRACKED ? this.previousObjects.get(key) : null;
        if (key != UNTRACKED) {
            this.objects.put(key, new TrackedObject(firstVertex, vertexCount, this.objectOrigin));
        }
        if (previous != null && previous.vertexCount == vertexCount) {
            this.mesh.copyPreviousPositions(firstVertex, vertexCount, previous.firstVertex);
            return;
        }

        // New, or put on armour, say: no vertex has a counterpart, so follow the object as a whole.
        Vec3 offset = this.camera.subtract(this.previousCamera);
        if (previous != null) {
            offset = offset.subtract(this.objectOrigin.subtract(previous.origin));
        }
        this.mesh.offsetPreviousPositions(firstVertex, vertexCount,
                (float) offset.x, (float) offset.y, (float) offset.z);
    }

    /** How many vertices this frame has so far. What {@link #consumer} returned last is complete after this. */
    int completeVertices() {
        this.consumer.end();
        return this.mesh.vertexCount();
    }

    /** Remembers which vertices a model added, from {@code firstVertex} up to the last one. */
    void endModel(Model<?> model, int firstVertex) {
        this.modelPasses.add(new ModelPass(model, firstVertex, this.completeVertices()));
    }

    /** Vanilla draws some glints in a pass of their own over a model that this object already has. */
    void addGlint(Model<?> model, int glint) {
        for (ModelPass pass : this.modelPasses) {
            if (pass.model == model) {
                this.consumer.addGlint(this.mesh, pass.firstVertex, pass.endVertex, glint);
            }
        }
    }

    /** Whether vanilla must not draw the overlays of the current object, or not yet. */
    boolean skipsOverlays() {
        return this.shadowOnly || this.handPlacement != null;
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
        if (material == null || this.overlaysOnly || this.shadowOnly && !material.castsShadow()) {
            return null;
        }

        float spacing = this.isHand() ? HAND_LAYER_SPACING : LAYER_SPACING;
        this.consumer.begin(this.mesh, material, Math.max(layer, 0) * spacing);

        int mask = material.castsShadow() ? TlasBuilder.MASK_OPAQUE : TlasBuilder.MASK_TRANSLUCENT;
        int flags = material.flags();
        if (this.shadowOnly) {
            mask = TlasBuilder.MASK_SHADOW_ONLY;
        } else if (this.isHand()) {
            mask = material.castsShadow() ? TlasBuilder.MASK_HAND : TlasBuilder.MASK_HAND_TRANSLUCENT;
            flags |= GeometryFlags.HAND;
        }
        this.mesh.selectBucket(new DynamicMesh.Bucket(mask, material.textureIndex(), material.layer(), flags,
                surface));
        return this.consumer;
    }

    /** Builds the captured frame's BLASes. */
    public void build(VkCommandBuffer cb, int frame) {
        this.endObject();
        this.blases = this.blasBuilder.build(cb, frame, this.mesh);
    }

    /** This frame's BLASes after {@link #build}, at most one per instance mask. */
    public List<DynamicBlas> blases() {
        return this.blases;
    }

    public Stats stats() {
        DynamicBlasBuilder.Stats blas = this.blasBuilder.stats();
        return new Stats(this.objects.size(), blas.triangleCount(), blas.structureBytes(), blas.geometryBytes(),
                blas.scratchBytes());
    }

    /** Forgets all objects, whose ids mean something else in the next world. */
    public void clear() {
        this.mesh.clear();
        this.particleFrame = new Object();
        this.previousParticleFrame = null;
        this.objects.clear();
        this.previousObjects.clear();
        this.hiddenShadowCasters.clear();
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
