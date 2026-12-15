package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import net.minecraft.core.BlockPos;

import java.util.List;

/** A section's opaque or translucent quads, one geometry per layer. Vertices are relative to the origin. */
record SectionBlas(AccelerationStructure structure, BlockPos origin, List<SectionGeometry.Layer> layers,
                   boolean translucent) {
}
