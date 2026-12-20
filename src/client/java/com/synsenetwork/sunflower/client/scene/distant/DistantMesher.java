package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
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
import java.util.Arrays;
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
    /** Where the connections of glass begin in the light word, as in {@code vertex_light_word.slang}. */
    private static final int CONNECTIONS_SHIFT = 24;
    /** The same split as {@code SectionBlas.Kind}: what rays stop at, and what they look through. */
    private static final List<List<ChunkSectionLayer>> KINDS = List.of(
            List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT), List.of(ChunkSectionLayer.TRANSLUCENT));

    private final DistantGreedyMesher greedyMesher = new DistantGreedyMesher();
    private final DistantMeshBuffers buffers;
    /** One list per section of the current and previous surface. Only the faces in them belong to a tile. */
    private final List<List<DistantFace>> groups = new ArrayList<>();
    private int usedGroups;

    DistantMesher(DistantMeshBuffers buffers) {
        this.buffers = buffers;
    }

    /** New contents and the section positions that keep all their existing meshes. */
    record Result(List<DistantGeometry> geometries, LongSet retained) {
    }

    Result whole(DistantSurface surface, DistantMaterials materials) {
        List<DistantGeometry> geometries = new ArrayList<>(KINDS.size());
        this.meshKinds(null, Arrays.asList(surface.faces()), materials, geometries);
        return new Result(geometries, LongSets.EMPTY_SET);
    }

    /** @param previous surface of the current section meshes, null for the first split or after a reload */
    Result sections(DistantTile tile, DistantSurface surface, @Nullable DistantSurface previous,
                    DistantMaterials materials) {
        Long2ObjectMap<List<DistantFace>> old = previous == null ? null : this.group(tile, previous);
        LongSet retained = new LongOpenHashSet();
        List<DistantGeometry> geometries = new ArrayList<>();
        for (Long2ObjectMap.Entry<List<DistantFace>> entry : this.group(tile, surface).long2ObjectEntrySet()) {
            long pos = entry.getLongKey();
            if (old != null && entry.getValue().equals(old.get(pos))) {
                retained.add(pos);
                continue;
            }
            this.meshKinds(SectionPos.of(pos), entry.getValue(), materials, geometries);
        }
        for (int i = 0; i < this.usedGroups; i++) {
            this.groups.get(i).clear();
        }
        this.usedGroups = 0;
        return new Result(geometries, retained);
    }

    private Long2ObjectMap<List<DistantFace>> group(DistantTile tile, DistantSurface surface) {
        Long2ObjectLinkedOpenHashMap<List<DistantFace>> sections = new Long2ObjectLinkedOpenHashMap<>();
        for (DistantFace face : surface.faces()) {
            long pos = SectionPos.asLong((tile.x() + face.x()) >> 4, Mth.floor(face.bottom()) >> 4,
                    (tile.z() + face.z()) >> 4);
            List<DistantFace> group = sections.get(pos);
            if (group == null) {
                if (this.usedGroups == this.groups.size()) {
                    this.groups.add(new ArrayList<>());
                }
                group = this.groups.get(this.usedGroups++);
                sections.put(pos, group);
            }
            group.add(face);
        }
        return sections;
    }

    private void meshKinds(@Nullable SectionPos section, List<DistantFace> faces, DistantMaterials materials,
                           List<DistantGeometry> geometries) {
        DistantMaterials.Material[] looks = new DistantMaterials.Material[faces.size()];
        int[] quads = new int[ChunkSectionLayer.values().length];
        for (int i = 0; i < looks.length; i++) {
            DistantFace face = faces.get(i);
            looks[i] = materials.get(face.state(), face.direction());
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
                    greedy = this.greedyMesher.build(faces, looks, layer, quads[layer.ordinal()]);
                }
            }

            int vertexBytes = quadCount * DistantGeometry.QUAD_BYTES;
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
                    this.write(pages[vertexOffset / DistantMeshBuffers.PAGE_BYTES], faces.get(i), looks[i]);
                    vertexOffset += DistantGeometry.QUAD_BYTES;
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
    private void write(ByteBuffer out, DistantFace face, DistantMaterials.Material material) {
        TextureAtlasSprite sprite = material.sprite();
        int color = material.tinted() ? Integer.reverseBytes(face.tint() << 8 | 0xFF) : -1;
        // Block light in bits 4–7 and sky light in bits 20–23 as vanilla has them, then the tags that
        // vertex_light_word.slang reads.
        int word = (face.light() & 0xF0) | (face.light() & 0xF) << 20 | material.lightTags();
        if (material.joinsGlass()) {
            word |= face.connections() << CONNECTIONS_SHIFT;
        }

        int x = face.x();
        int z = face.z();
        int right = x + face.size();
        int back = z + face.size();
        int x0 = x, x1 = right, z0 = z, z1 = z;
        float y0 = face.top(), y1 = face.bottom();
        int dz = 0;
        switch (face.direction()) {
            case UP -> {
                y1 = face.top();
                dz = face.size();
            }
            case DOWN -> {
                y0 = face.bottom();
                z0 = z1 = back;
                dz = -face.size();
            }
            case WEST -> {
                x1 = x;
                z1 = back;
            }
            case EAST -> {
                x0 = right;
                z0 = back;
            }
            case NORTH -> {
                x0 = right;
                x1 = x;
            }
            case SOUTH -> z0 = z1 = back;
        }

        out.putFloat(x0).putFloat(y0).putFloat(z0).putInt(color);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV0()).putInt(word);
        out.putFloat(x0).putFloat(y1).putFloat(z0 + dz).putInt(color);
        out.putFloat(sprite.getU0()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y1).putFloat(z1 + dz).putInt(color);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV1()).putInt(word);
        out.putFloat(x1).putFloat(y0).putFloat(z1).putInt(color);
        out.putFloat(sprite.getU1()).putFloat(sprite.getV0()).putInt(word);
    }
}
