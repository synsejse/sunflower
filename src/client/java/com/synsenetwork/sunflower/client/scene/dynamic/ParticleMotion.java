package com.synsenetwork.sunflower.client.scene.dynamic;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The vertices of one particle in the last traced mesh. A frame's token belongs to that mesh alone, so a particle
 * that left the view, or outlived a history reset, can't take the positions of another.
 */
public final class ParticleMotion {
    /** Vanilla groups quads by layer and keeps their order within each layer. */
    public interface Holder {
        Batch sunflower$particleBatch();
    }

    /** The identity of each quad alongside vanilla's positions, cleared with the render state. */
    public static final class Batch {
        private final Map<SingleQuadParticle.Layer, List<ParticleMotion>> layers = new HashMap<>();

        public void add(SingleQuadParticle.Layer layer, ParticleMotion particle) {
            this.layers.computeIfAbsent(layer, ignored -> new ArrayList<>()).add(particle);
        }

        public void clear() {
            this.layers.values().forEach(List::clear);
        }

        void apply(SingleQuadParticle.Layer layer, DynamicMesh mesh, int first,
                   @Nullable Object previous, Object frame, Vec3 cameraOffset) {
            List<ParticleMotion> quads = this.layers.get(layer);
            int perQuad = 2 * DynamicMesh.VERTICES_PER_TRIANGLE;
            // A custom particle may submit quads without going through SingleQuadParticle.
            int vertexCount = mesh.vertexCount() - first;
            if (quads == null || vertexCount != quads.size() * perQuad) {
                mesh.offsetPreviousPositions(first, vertexCount, cameraOffset);
                return;
            }

            // Some particles (a shriek, for example) emit several quads together.
            for (int i = 0; i < quads.size();) {
                ParticleMotion particle = quads.get(i);
                int start = i++;
                while (i < quads.size() && quads.get(i) == particle) {
                    i++;
                }
                int vertex = first + start * perQuad;
                int count = (i - start) * perQuad;
                if (previous != null && particle.frame == previous && particle.vertexCount == count) {
                    mesh.copyPreviousPositions(vertex, count, particle.firstVertex);
                } else {
                    mesh.offsetPreviousPositions(vertex, count, cameraOffset);
                }
                particle.frame = frame;
                particle.firstVertex = vertex;
                particle.vertexCount = count;
            }
        }
    }

    private @Nullable Object frame;
    private int firstVertex;
    private int vertexCount;
}
