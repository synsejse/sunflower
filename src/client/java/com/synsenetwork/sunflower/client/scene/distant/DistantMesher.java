package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.LightWord;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the faces of a tile into the contents of its BLASes, which {@link DistantMeshBuilder} uploads: one of each
 * kind for the whole tile, or for each section where the tile meets full-detail terrain. The faces of
 * {@code GreedyMesh.LAYERS} go through {@link DistantGreedyMesher} first. Every thread that meshes has one of its own,
 * as the scratch space of that mesher serves one mesh after the other: the mesh worker for most tiles, and the render
 * thread when full detail overtakes it. A changed tile keeps the BLASes of sections whose faces are identical.
 */
final class DistantMesher {
    /** A {@code SurfaceMaterial} ordinal per quad, as in {@code SectionMaterialBuffer}. */
    private static final int MATERIAL_ID_BYTES = Character.BYTES;
    /** The same split as {@code SectionBlas.Kind}: what rays stop at, and what they look through. */
    private static final List<List<ChunkSectionLayer>> KINDS = List.of(
            List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT), List.of(ChunkSectionLayer.TRANSLUCENT));

    private final DistantGreedyMesher greedyMesher = new DistantGreedyMesher();
    private final DistantMeshBuffers buffers;
    /** Reusable face indices, one list per section of the current and previous surface. */
    private final List<IntList> groups = new ArrayList<>();
    private int usedGroups;

    DistantMesher(DistantMeshBuffers buffers) {
        this.buffers = buffers;
    }

    /** New contents and the section positions that keep all their existing meshes. */
    record Result(List<DistantGeometry> geometries, LongSet retained) {
    }

    Result whole(DistantSurface surface, DistantMaterials materials) {
        List<DistantGeometry> geometries = new ArrayList<>(KINDS.size());
        this.meshKinds(null, surface, null, materials, geometries);
        return new Result(geometries, LongSets.EMPTY_SET);
    }

    /** @param previous surface of the current section meshes, null for the first split or after a reload */
    Result sections(DistantTile tile, DistantSurface surface, @Nullable DistantSurface previous,
                    DistantMaterials materials) {
        Long2ObjectMap<IntList> old = previous == null ? null : this.group(tile, previous);
        LongSet retained = new LongOpenHashSet();
        List<DistantGeometry> geometries = new ArrayList<>();
        for (Long2ObjectMap.Entry<IntList> entry : this.group(tile, surface).long2ObjectEntrySet()) {
            long pos = entry.getLongKey();
            if (old != null && surface.matches(entry.getValue(), previous, old.get(pos))) {
                retained.add(pos);
                continue;
            }
            this.meshKinds(SectionPos.of(pos), surface, entry.getValue(), materials, geometries);
        }
        for (int i = 0; i < this.usedGroups; i++) {
            this.groups.get(i).clear();
        }
        this.usedGroups = 0;
        return new Result(geometries, retained);
    }

    private Long2ObjectMap<IntList> group(DistantTile tile, DistantSurface surface) {
        Long2ObjectLinkedOpenHashMap<IntList> sections = new Long2ObjectLinkedOpenHashMap<>();
        for (int index = 0; index < surface.count(); index++) {
            long pos = SectionPos.asLong((tile.x() + surface.x(index)) >> 4, Mth.floor(surface.bottom(index)) >> 4,
                    (tile.z() + surface.z(index)) >> 4);
            IntList group = sections.get(pos);
            if (group == null) {
                if (this.usedGroups == this.groups.size()) {
                    this.groups.add(new IntArrayList());
                }
                group = this.groups.get(this.usedGroups++);
                sections.put(pos, group);
            }
            group.add(index);
        }
        return sections;
    }

    private void meshKinds(@Nullable SectionPos section, DistantSurface surface, @Nullable IntList faces,
                           DistantMaterials materials, List<DistantGeometry> geometries) {
        int count = faces == null ? surface.count() : faces.size();
        DistantMaterials.Material[] looks = new DistantMaterials.Material[count];
        int[] quads = new int[ChunkSectionLayer.values().length];
        for (int i = 0; i < looks.length; i++) {
            int index = faces == null ? i : faces.getInt(i);
            looks[i] = surface.isCovered(index) ? materials.covered(surface.state(index))
                    : materials.get(surface.state(index), surface.direction(index));
            quads[looks[i].layer().ordinal()]++;
        }

        for (List<ChunkSectionLayer> kind : KINDS) {
            int quadCount = 0;
            int materialBytes = 0;
            for (ChunkSectionLayer layer : kind) {
                quadCount += quads[layer.ordinal()];
                materialBytes += this.materialBytes(quads[layer.ordinal()]);
            }
            if (quadCount == 0) {
                continue;
            }

            // The materials of each layer follow all vertices, as loadMaterial in terrain.slang reads them, and the
            // face map follows those. The indices of joined faces are for the build alone, so they stay behind in
            // the staging buffer.
            GreedyMesh greedy = null;
            for (ChunkSectionLayer layer : kind) {
                if (GreedyMesh.LAYERS.contains(layer)) {
                    greedy = this.greedyMesher.build(surface, faces, looks, layer, quads[layer.ordinal()]);
                }
            }

            int vertexBytes = quadCount * SectionGeometry.QUAD_BYTES;
            int faceMapOffset = vertexBytes + materialBytes;
            int uploadBytes = faceMapOffset + (greedy != null ? greedy.sizeBytes() : 0);
            ByteBuffer[] pages = this.buffers.take(faceMapOffset);
            int vertexOffset = 0;
            List<DistantGeometry.Part> parts = new ArrayList<>(kind.size());
            int materialOffset = vertexBytes;
            for (ChunkSectionLayer layer : kind) {
                int layerQuads = quads[layer.ordinal()];
                if (layerQuads == 0) {
                    continue;
                }

                parts.add(new DistantGeometry.Part(layer, vertexOffset / SectionGeometry.VERTEX_BYTES, layerQuads,
                        materialOffset));
                int id = materialOffset;
                for (int i = 0; i < looks.length; i++) {
                    if (looks[i].layer() != layer) {
                        continue;
                    }
                    int index = faces == null ? i : faces.getInt(i);
                    this.write(pages[vertexOffset / DistantMeshBuffers.PAGE_BYTES], surface, index, looks[i]);
                    vertexOffset += SectionGeometry.QUAD_BYTES;
                    pages[id / DistantMeshBuffers.PAGE_BYTES].putChar(id % DistantMeshBuffers.PAGE_BYTES,
                            (char) looks[i].surface().ordinal());
                    id += MATERIAL_ID_BYTES;
                }
                materialOffset += this.materialBytes(layerQuads);
            }
            // The face map already exists as words in the greedy mesh. Only the indices still need encoding.
            ByteBuffer[] indices = this.buffers.take(greedy == null ? 0 : greedy.indexBytes());
            if (greedy != null) {
                greedy.writeIndices(indices);
            }

            geometries.add(new DistantGeometry(section, List.copyOf(parts), pages, indices, uploadBytes,
                    faceMapOffset, greedy));
        }
    }

    /** Shaders read two IDs at once, so every layer's start at a whole word. */
    private int materialBytes(int quadCount) {
        return Math.ceilDiv(quadCount * MATERIAL_ID_BYTES, Integer.BYTES) * Integer.BYTES;
    }

    /** One quad in the section vertex format, across from its top left corner and then down, facing out. */
    private void write(ByteBuffer out, DistantSurface surface, int index, DistantMaterials.Material material) {
        TextureAtlasSprite sprite = material.sprite();
        int color = material.tinted() ? Integer.reverseBytes(surface.tint(index) << 8 | 0xFF) : -1;
        // Every triangle has the color in its first and last corner, which leaves the other for the way to the texture
        // of the fringe. See addFringe in terrain.slang.
        TextureAtlasSprite fringe = material.fringe();
        int middleColor = fringe == null ? color
                : snorm16(fringe.getU0() - sprite.getU0()) | snorm16(fringe.getV0() - sprite.getV0()) << 16;
        // Block light in bits 4–7 and sky light in bits 20–23 as vanilla has them, then our own.
        int word = (surface.light(index) & 0xF0) | (surface.light(index) & 0xF) << 20 | material.lightTags();
        if (material.joinsGlass()) {
            word |= surface.connections(index) << LightWord.CONNECTIONS_SHIFT;
        }

        int x = surface.x(index);
        int z = surface.z(index);
        int right = x + surface.size(index);
        int back = z + surface.size(index);
        float plane = surface.plane(index);
        float x0 = x, x1 = right, z0 = z, z1 = z;
        float y0 = surface.top(index), y1 = surface.bottom(index);
        int dz = 0;
        switch (surface.direction(index)) {
            case UP -> {
                y1 = plane;
                dz = surface.size(index);
            }
            case DOWN -> {
                y0 = plane;
                z0 = z1 = back;
                dz = -surface.size(index);
            }
            case WEST -> {
                x0 = x1 = plane;
                z1 = back;
            }
            case EAST -> {
                x0 = x1 = plane;
                z0 = back;
            }
            case NORTH -> {
                x0 = right;
                x1 = x;
                z0 = z1 = plane;
            }
            case SOUTH -> z0 = z1 = plane;
        }

        out.putFloat(x0).putFloat(y0).putFloat(z0).putInt(color);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV0()).putInt(word);
        out.putFloat(x0).putFloat(y1).putFloat(z0 + dz).putInt(middleColor);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y1).putFloat(z1 + dz).putInt(color);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y0).putFloat(z1).putInt(middleColor);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV0()).putInt(word);
    }

    /** The lower half of a word, as {@code unpackSnorm2x16ToFloat} reads it. */
    private static int snorm16(float value) {
        return Math.round(value * Short.MAX_VALUE) & 0xFFFF;
    }
}
