package com.synsenetwork.sunflower.client.scene.foliage;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.scene.section.SectionMaterials;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Marks the foliage in a section's vertices while a mesh worker compiles it, and puts what can move at the end of each
 * layer. Works on the finished vertices because Fabric's renderers replace vanilla's way of making them.
 *
 * <p>The marks take up bits that are always 0 in vanilla's light, mirrored in {@code vertex_light_word.slang}: 8 to 13
 * how far wind moves the vertex, 14 and 15 a {@link FoliageType.Wave}, 24 to 26 a {@link FoliageType.Shading}, and 27
 * whether it gives way to whoever walks through it.
 */
public final class FoliageMesher {
    private static final int VERTICES_PER_QUAD = 4;
    private static final int QUAD_BYTES = VERTICES_PER_QUAD * SectionGeometry.VERTEX_BYTES;

    // Within DefaultVertexFormat.BLOCK.
    private static final int OFFSET_V = 20;
    private static final int OFFSET_LIGHT = 24;

    private static final int LIGHT_MASK = 0x00FF00FF;
    private static final int WEIGHT_SHIFT = 8;
    private static final int MAX_WEIGHT = 63;
    private static final int WAVE_SHIFT = 14;
    static final int SHADING_SHIFT = 24;
    private static final int BENDS_SHIFT = 27;

    /** Wind only reaches places where the sky light is nearly full. */
    private static final float SHELTERED_SKY_LIGHT = 0.87F;
    private static final float SKY_LIGHT_TO_FULL_WIND = 0.1F;
    private static final float MAX_LIGHT_LEVEL = 15;
    private static final float VINE_SHARE = 0.75F;
    /** Plants stand still where they meet the ground. They may be planted this far below a block's floor. */
    private static final float ROOT_DEPTH = 0.21F;
    /** The height above that in which they still count as rooted. */
    private static final float ROOT_RANGE = 0.26F;
    private static final float ANCHOR_REACH = 0.1F;
    private static final float BAMBOO_STALK_WIDTH = 0.5F;
    /** Any that no edge of a plant is perpendicular to, so that rounding can't decide which corner is the lowest. */
    private static final Vector3f SPLIT_DIRECTION = new Vector3f(0.37F, 1, 0.61F);

    private static final int CORNERS_PER_AXIS = SectionPos.SECTION_SIZE + 1;
    private static final byte UNKNOWN_WEIGHT = -1;

    /** The vertices that one foliage block added to a layer. */
    private record Run(FoliageType type, BlockPos pos, int firstVertex, int endVertex) {
    }

    private final FoliageClassifier classifier;
    private final BlockAndTintGetter region;
    private final BlockPos origin;
    private final boolean hasSkyLight;
    private final Map<ChunkSectionLayer, List<Run>> runs = new EnumMap<>(ChunkSectionLayer.class);
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private byte @Nullable [] cornerWeights;

    public FoliageMesher(FoliageClassifier classifier, BlockAndTintGetter region, SectionPos section) {
        this.classifier = classifier;
        this.region = region;
        this.origin = section.origin();
        this.hasSkyLight = region.getLightEngine().getLayerListener(LightLayer.SKY)
                != LayerLightEventListener.DummyLightLayerEventListener.INSTANCE;
    }

    /** Only models that added faces to the solid or cutout layer can have foliage. */
    public void addBlock(BlockPos pos, BlockState state, int firstSolid, int endSolid, int firstCutout, int endCutout) {
        FoliageType type = this.classifier.classify(state);
        if (type == null) {
            return;
        }
        if (type == FoliageType.WILD && !this.standsOnGround(pos)) {
            type = FoliageType.WILD_HANGING;
        }

        BlockPos block = pos.immutable();
        if (firstSolid < endSolid) {
            this.runs.computeIfAbsent(ChunkSectionLayer.SOLID, key -> new ArrayList<>())
                    .add(new Run(type, block, firstSolid * VERTICES_PER_QUAD, endSolid * VERTICES_PER_QUAD));
        }
        if (firstCutout < endCutout) {
            this.runs.computeIfAbsent(ChunkSectionLayer.CUTOUT, key -> new ArrayList<>())
                    .add(new Run(type, block, firstCutout * VERTICES_PER_QUAD, endCutout * VERTICES_PER_QUAD));
        }
    }

    /** Marks and sorts the vertices of a compiled section before vanilla uploads them. */
    public void finish(Map<ChunkSectionLayer, MeshData> renderedLayers, SectionMaterials materials) {
        this.runs.forEach((layer, layerRuns) -> {
            MeshData mesh = renderedLayers.get(layer);
            if (mesh == null) {
                return;
            }

            ByteBuffer vertices = mesh.vertexBuffer();
            BitSet waving = new BitSet();
            for (Run run : layerRuns) {
                this.mark(vertices, run, waving);
            }

            int quadCount = mesh.drawState().vertexCount() / VERTICES_PER_QUAD;
            this.moveToEnd(vertices, waving, quadCount);
            materials.moveToEnd(layer, waving, quadCount);
        });
    }

    private void mark(ByteBuffer vertices, Run run, BitSet waving) {
        FoliageType type = run.type;
        // Plants move as a whole. Each corner of leaves moves on its own, or gaps would open between blocks.
        int blockWeight = type.wave == FoliageType.Wave.NONE || type.wave == FoliageType.Wave.LEAVES
                ? 0
                : this.windWeight(this.skyLight(run.pos.getX(), run.pos.getY(), run.pos.getZ()));

        for (int first = run.firstVertex; first < run.endVertex; first += VERTICES_PER_QUAD) {
            int quadOffset = first * SectionGeometry.VERTEX_BYTES;
            this.alignSplit(vertices, quadOffset);

            int shading = this.takesFoliageLight(vertices, type, quadOffset) ? type.shading.ordinal() : 0;
            float middleV = 0;
            for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
                middleV += vertices.getFloat(quadOffset + vertex * SectionGeometry.VERTEX_BYTES + OFFSET_V)
                        / VERTICES_PER_QUAD;
            }

            for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
                int offset = quadOffset + vertex * SectionGeometry.VERTEX_BYTES;
                Vector3f position = this.position(vertices, offset);
                boolean isTop = vertices.getFloat(offset + OFFSET_V) < middleV;
                boolean isRooted = switch (type) {
                    case UPPER_HALF -> false;
                    case WILD, WILD_HANGING -> this.isHeld(position);
                    default -> !isTop && Mth.frac(position.y + ROOT_DEPTH) <= ROOT_RANGE;
                };
                int weight = switch (type) {
                    case GROUNDED, FIREFLY_BUSH, UPPER_HALF, WILD, WILD_HANGING -> isRooted ? 0 : blockWeight;
                    case NETHER_VINE -> this.isAnchored(position) ? 0 : blockWeight;
                    case LEAVES -> this.cornerWeight(position);
                    case VINE -> Math.round(this.cornerWeight(position) * VINE_SHARE);
                    case STILL, POTTED, BAMBOO, STILL_LEAVES -> 0;
                };

                int wave = weight > 0 ? type.wave.ordinal() : 0;
                int bends = type.bends && !isRooted ? 1 : 0;
                vertices.putInt(offset + OFFSET_LIGHT, vertices.getInt(offset + OFFSET_LIGHT) & LIGHT_MASK
                        | weight << WEIGHT_SHIFT | wave << WAVE_SHIFT | shading << SHADING_SHIFT
                        | bends << BENDS_SHIFT);
                if (weight > 0 || bends > 0) {
                    waving.set(first / VERTICES_PER_QUAD);
                }
            }
        }
    }

    /**
     * Makes both sides of a plant, or of two leaves that touch, split into the same triangles: along the diagonal from
     * their lowest corner. Wind bends quads, and sides that bend along different diagonals come apart in the middle,
     * where one then keeps the light from the other.
     */
    private void alignSplit(ByteBuffer vertices, int quadOffset) {
        int lowest = 0;
        float lowestHeight = Float.POSITIVE_INFINITY;
        for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
            float height = this.position(vertices, quadOffset + vertex * SectionGeometry.VERTEX_BYTES)
                    .dot(SPLIT_DIRECTION);
            if (height < lowestHeight) {
                lowest = vertex;
                lowestHeight = height;
            }
        }
        // QuadIndexBuffer splits between the first and the third vertex.
        if (lowest % 2 == 0) {
            return;
        }

        byte[] quad = new byte[QUAD_BYTES];
        vertices.get(quadOffset, quad);
        vertices.put(quadOffset, quad, SectionGeometry.VERTEX_BYTES, QUAD_BYTES - SectionGeometry.VERTEX_BYTES);
        vertices.put(quadOffset + QUAD_BYTES - SectionGeometry.VERTEX_BYTES, quad, 0, SectionGeometry.VERTEX_BYTES);
    }

    /** Whether a quad belongs to the plant, where a block has other parts too. */
    private boolean takesFoliageLight(ByteBuffer vertices, FoliageType type, int quadOffset) {
        if (type != FoliageType.POTTED && type != FoliageType.BAMBOO) {
            return true;
        }

        Vector3f corner = this.position(vertices, quadOffset);
        Vector3f diagonal = this.position(vertices, quadOffset + 2 * SectionGeometry.VERTEX_BYTES).sub(corner);
        if (type == FoliageType.BAMBOO) {
            return Math.max(Math.abs(diagonal.x), Math.abs(diagonal.z)) > BAMBOO_STALK_WIDTH;
        }

        Vector3f side = this.position(vertices, quadOffset + SectionGeometry.VERTEX_BYTES).sub(corner);
        float eastward = Math.abs(side.cross(diagonal).normalize().x);
        return Math.abs(eastward - 0.5F) < 0.4F;
    }

    private Vector3f position(ByteBuffer vertices, int offset) {
        return new Vector3f(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8));
    }

    /** Whether a vertex of a hanging or climbing vine touches the block that it grows from. */
    private boolean isAnchored(Vector3f position) {
        return this.isSupport(position, ANCHOR_REACH) || this.isSupport(position, -ANCHOR_REACH);
    }

    private boolean isSupport(Vector3f position, float offsetY) {
        this.cursor.set(this.origin.getX() + Mth.floor(position.x),
                this.origin.getY() + Mth.floor(position.y + offsetY),
                this.origin.getZ() + Mth.floor(position.z));
        BlockState state = this.region.getBlockState(this.cursor);
        return !state.isAir() && this.classifier.classify(state) != FoliageType.NETHER_VINE;
    }

    /** Whether a plant of a mod, or the ones below it, rest on a block. */
    private boolean standsOnGround(BlockPos pos) {
        for (int depth = 1; depth <= SectionPos.SECTION_SIZE; depth++) {
            this.cursor.setWithOffset(pos, 0, -depth, 0);
            if (this.classifier.classify(this.region.getBlockState(this.cursor)) != FoliageType.WILD) {
                return this.holdsPlants(this.cursor);
            }
        }
        return false;
    }

    /** Whether a vertex of a mod's plant is in or next to a block that holds it. */
    private boolean isHeld(Vector3f position) {
        for (int x = Mth.floor(position.x - ANCHOR_REACH); x <= Mth.floor(position.x + ANCHOR_REACH); x++) {
            for (int y = Mth.floor(position.y - ANCHOR_REACH); y <= Mth.floor(position.y + ANCHOR_REACH); y++) {
                for (int z = Mth.floor(position.z - ANCHOR_REACH); z <= Mth.floor(position.z + ANCHOR_REACH); z++) {
                    if (this.holdsPlants(this.cursor.setWithOffset(this.origin, x, y, z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Whatever one can't walk through, and the part of a plant that is under water. */
    private boolean holdsPlants(BlockPos pos) {
        BlockState state = this.region.getBlockState(pos);
        return !state.getCollisionShape(this.region, pos).isEmpty()
                || this.classifier.classify(state) == FoliageType.STILL;
    }

    /** From the open cells around the nearest block corner, so that all faces that meet there agree. */
    private int cornerWeight(Vector3f position) {
        int x = Math.clamp(Math.round(position.x), 0, SectionPos.SECTION_SIZE);
        int y = Math.clamp(Math.round(position.y), 0, SectionPos.SECTION_SIZE);
        int z = Math.clamp(Math.round(position.z), 0, SectionPos.SECTION_SIZE);
        if (this.cornerWeights == null) {
            this.cornerWeights = new byte[CORNERS_PER_AXIS * CORNERS_PER_AXIS * CORNERS_PER_AXIS];
            Arrays.fill(this.cornerWeights, UNKNOWN_WEIGHT);
        }

        int index = (y * CORNERS_PER_AXIS + z) * CORNERS_PER_AXIS + x;
        if (this.cornerWeights[index] != UNKNOWN_WEIGHT) {
            return this.cornerWeights[index];
        }

        int lightSum = 0;
        int openCells = 0;
        for (int cell = 0; cell < 8; cell++) {
            int light = this.skyLight(this.origin.getX() + x - (cell & 1), this.origin.getY() + y - (cell >> 1 & 1),
                    this.origin.getZ() + z - (cell >> 2));
            lightSum += light;
            openCells += light > 0 ? 1 : 0;
        }

        int weight = this.windWeight((float) lightSum / Math.max(openCells, 1));
        this.cornerWeights[index] = (byte) weight;
        return weight;
    }

    private int skyLight(int x, int y, int z) {
        return this.region.getBrightness(LightLayer.SKY, this.cursor.set(x, y, z));
    }

    /** There is no shelter where there is no sky, as in the Nether. */
    private int windWeight(float skyLight) {
        if (!this.hasSkyLight) {
            return MAX_WEIGHT;
        }

        float exposure = (skyLight / MAX_LIGHT_LEVEL - SHELTERED_SKY_LIGHT) / SKY_LIGHT_TO_FULL_WIND;
        return Math.round(Math.clamp(exposure, 0, 1) * MAX_WEIGHT);
    }

    private void moveToEnd(ByteBuffer vertices, BitSet waving, int quadCount) {
        int wavingCount = waving.cardinality();
        if (wavingCount == 0 || wavingCount == quadCount) {
            return;
        }

        long base = MemoryUtil.memAddress0(vertices);
        long moved = MemoryUtil.nmemAllocChecked((long) wavingCount * QUAD_BYTES);
        try {
            long nextMoved = moved;
            int nextStill = waving.nextSetBit(0);
            for (int quad = nextStill; quad < quadCount; quad++) {
                long source = base + (long) quad * QUAD_BYTES;
                if (waving.get(quad)) {
                    MemoryUtil.memCopy(source, nextMoved, QUAD_BYTES);
                    nextMoved += QUAD_BYTES;
                } else {
                    MemoryUtil.memCopy(source, base + (long) nextStill * QUAD_BYTES, QUAD_BYTES);
                    nextStill++;
                }
            }
            MemoryUtil.memCopy(moved, base + (long) nextStill * QUAD_BYTES, (long) wavingCount * QUAD_BYTES);
        } finally {
            MemoryUtil.nmemFree(moved);
        }
    }
}
