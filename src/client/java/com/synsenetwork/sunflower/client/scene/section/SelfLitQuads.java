package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

/**
 * Finds quads that a model lights up although their block gives off no light, such as the ores of resource packs with
 * {@code light_emission} or Continuity's emissive textures. All that is left of that in the vertices is light that
 * doesn't come from anywhere around.
 *
 * <p>The quads get back the light of their surroundings. The model's goes into bits 28 to 31, which are always 0 in
 * vanilla's light and mirrored in {@code vertex_light_word.slang}.
 */
final class SelfLitQuads {
    private static final int VERTICES_PER_QUAD = 4;
    private static final int QUAD_BYTES = VERTICES_PER_QUAD * SectionGeometry.VERTEX_BYTES;

    /** Within DefaultVertexFormat.BLOCK. */
    private static final int OFFSET_LIGHT = 24;
    /** What other classes keep between vanilla's light, such as the marks of foliage. */
    private static final int MARKS_MASK = 0xFF00FF00;
    private static final int OWN_LIGHT_SHIFT = 28;
    /** How far behind a face its block is looked for, in blocks. */
    private static final float INSIDE = 0.01F;

    private final BlockAndTintGetter region;
    private final BlockPos origin;

    SelfLitQuads(BlockAndTintGetter region, SectionPos section) {
        this.region = region;
        this.origin = section.origin();
    }

    void mark(@Nullable MeshData mesh) {
        if (mesh == null) {
            return;
        }

        ByteBuffer vertices = mesh.vertexBuffer();
        int end = mesh.drawState().vertexCount() * SectionGeometry.VERTEX_BYTES;
        for (int quadOffset = 0; quadOffset < end; quadOffset += QUAD_BYTES) {
            int light = vertices.getInt(quadOffset + OFFSET_LIGHT);
            int level = LightCoordsUtil.block(light);
            // Models raise the light of the sky as well, which spares most quads near lamps the search.
            if (level == 0 || LightCoordsUtil.sky(light) < level) {
                continue;
            }

            int lightAround = this.lightAround(vertices, quadOffset);
            if (LightCoordsUtil.block(lightAround) >= level) {
                continue;
            }
            for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
                int offset = quadOffset + vertex * SectionGeometry.VERTEX_BYTES + OFFSET_LIGHT;
                vertices.putInt(offset, vertices.getInt(offset) & MARKS_MASK | lightAround | level << OWN_LIGHT_SHIFT);
            }
        }
    }

    /** The most that vanilla can have found, which looks either in the block itself or in front of the face. */
    private int lightAround(ByteBuffer vertices, int quadOffset) {
        Vector3f first = this.position(vertices, quadOffset, 0);
        Vector3f second = this.position(vertices, quadOffset, 1);
        Vector3f third = this.position(vertices, quadOffset, 2);
        Vector3f fourth = this.position(vertices, quadOffset, 3);
        Vector3f middle = first.lerp(third, 0.5F, new Vector3f());
        Vector3f normal = third.sub(first).cross(fourth.sub(second)).normalize();

        Vector3f inside = middle.sub(normal.x * INSIDE, normal.y * INSIDE, normal.z * INSIDE);
        BlockPos block = this.origin.offset(BlockPos.containing(inside.x, inside.y, inside.z));
        BlockPos inFront = block.relative(Direction.getApproximateNearest(normal.x, normal.y, normal.z));
        return LightCoordsUtil.max(LightCoordsUtil.getLightCoords(this.region, block),
                LightCoordsUtil.getLightCoords(this.region, inFront));
    }

    private Vector3f position(ByteBuffer vertices, int quadOffset, int vertex) {
        return new Vector3f(quadOffset + vertex * SectionGeometry.VERTEX_BYTES, vertices);
    }
}
