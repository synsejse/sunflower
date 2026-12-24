package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** Stands in for a mod that draws a sky of its own: a green wall that begins straight ahead of whoever looks east. */
public final class TestSky {
    private static final int VERTEX_COUNT = 4;
    private static final int INDEX_COUNT = 6;
    private static final float DISTANCE = 50;
    private static final float SIZE = 100;
    private static final Vector4f GREEN = new Vector4f(0, 1, 0, 1);
    private static @Nullable GpuBuffer wall;

    private TestSky() {
    }

    /** On the render thread. */
    static void show() {
        try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(
                VERTEX_COUNT * DefaultVertexFormat.POSITION.getVertexSize())) {
            BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION);
            builder.addVertex(DISTANCE, -SIZE, 0);
            builder.addVertex(DISTANCE, -SIZE, SIZE);
            builder.addVertex(DISTANCE, SIZE, SIZE);
            builder.addVertex(DISTANCE, SIZE, 0);
            try (MeshData mesh = builder.buildOrThrow()) {
                wall = RenderSystem.getDevice().createBuffer(
                        () -> "test sky", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
            }
        }
    }

    /** On the render thread. */
    static void hide() {
        wall.close();
        wall = null;
    }

    public static void draw(RenderPass renderPass) {
        if (wall == null) {
            return;
        }

        RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indexBuffer = indices.getBuffer(INDEX_COUNT);
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms()
                .writeTransform(RenderSystem.getModelViewMatrixCopy(), GREEN);
        renderPass.setPipeline(RenderSystem.getCompiledPipeline(RenderPipelines.STARS));
        renderPass.setUniform("DynamicTransforms", transforms);
        renderPass.setVertexBuffer(0, wall.slice());
        renderPass.setIndexBuffer(indexBuffer, indices.type());
        renderPass.drawIndexed(INDEX_COUNT, 1, 0, 0, 0);
    }
}
