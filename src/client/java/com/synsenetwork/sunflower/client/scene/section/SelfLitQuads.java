package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.data.LightWord;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.QUAD_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTEX_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTICES_PER_QUAD;

/**
 * Finds quads that a model lights up although their block gives off no light, such as the ores of resource packs with
 * {@code light_emission} or Continuity's emissive textures. All that is left of that in the vertices is light that
 * doesn't come from anywhere around.
 *
 * <p>The quads get back the light of their surroundings, and the model's goes into {@link LightWord#MODEL_LIGHT_SHIFT}.
 */
final class SelfLitQuads {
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
        int end = mesh.drawState().vertexCount() * VERTEX_BYTES;
        for (int quadOffset = 0; quadOffset < end; quadOffset += QUAD_BYTES) {
            int light = vertices.getInt(quadOffset + LightWord.OFFSET);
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
                int offset = quadOffset + vertex * VERTEX_BYTES + LightWord.OFFSET;
                vertices.putInt(offset, vertices.getInt(offset) & ~LightWord.VANILLA_MASK | lightAround
                        | level << LightWord.MODEL_LIGHT_SHIFT);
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
        return new Vector3f(quadOffset + vertex * VERTEX_BYTES, vertices);
    }
}
