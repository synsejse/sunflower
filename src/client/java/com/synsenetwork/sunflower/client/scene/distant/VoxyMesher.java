package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the exposed faces of a tile on the worker, with reusable scratch space. One strip of samples from each
 * neighbouring tile decides which faces are exposed along the border. All coordinates except the face heights are
 * relative to the snapshot. Which blocks are drawn, how high and on which sides comes from their models, see
 * {@link DistantShape}, and which faces hide each other from vanilla's own culling. A read reuses identical faces
 * from the same column of the last read, even when earlier columns gained or lost faces.
 */
final class VoxyMesher {
    /**
     * Keep shallow openings under the terrain, and the floors of seas that the sky no longer lights. Cliffs also reach
     * the next column's ground. Deeper, only what the sky lights is kept, or everything in a dimension without sky.
     */
    private static final int SURFACE_DEPTH = 24;
    /** Every actual tint is an RGB value. */
    private static final int NO_TINT_YET = -1;
    private static final Direction[] DIRECTIONS = Direction.values();

    /** One face column, split horizontally where the neighbouring tile has finer detail. */
    private static final class Side {
        private Direction direction;
        private VoxyGrid grid;
        private int nx;
        private int nz;
        private int x;
        private int z;
        private int size;
        private int ground;
    }

    private final WorldEngine world;
    private final List<Side> sides = new ArrayList<>();
    private int sideCount;
    private final List<DistantFace> faces = new ArrayList<>();
    private final Registry<Biome> biomes;
    private final int bottom;
    private final int seaLevel;
    /** Without it, as in the Nether and the End, every exposed face counts, whatever is above it. */
    private final boolean hasSkyLight;
    private final long[] section = new long[WorldSection.SECTION_VOLUME];
    private final VoxyGrid grid;
    private final VoxyGrid west;
    private final VoxyGrid east;
    private final VoxyGrid north;
    private final VoxyGrid south;
    private final Int2ObjectMap<Biome> biomeById = new Int2ObjectOpenHashMap<>();
    private final DistantTints tints = new DistantTints();
    private final Map<BlockState, DistantShape> shapes = new IdentityHashMap<>();
    /** Scratch for {@link #connections}. */
    private final int[] offset = new int[3];
    /** What {@link #shapes} were measured from. Vanilla makes a new set on every resource reload. */
    private BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();

    VoxyMesher(ClientLevel level, WorldEngine world) {
        this.world = world;
        this.bottom = level.getMinY();
        this.seaLevel = level.getSeaLevel();
        this.hasSkyLight = level.dimensionType().hasSkyLight();
        int height = level.getHeight();
        this.grid = new VoxyGrid(this.bottom, height, DistantTile.SIZE * DistantTile.SIZE);
        this.west = new VoxyGrid(this.bottom, height, DistantTile.SIZE);
        this.east = new VoxyGrid(this.bottom, height, DistantTile.SIZE);
        this.north = new VoxyGrid(this.bottom, height, DistantTile.SIZE);
        this.south = new VoxyGrid(this.bottom, height, DistantTile.SIZE);
        this.biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
    }

    DistantSurface read(DistantTile tile, DistantTile.Sampling sampling, @Nullable DistantSurface previous) {
        BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
        if (models != this.models) {
            this.models = models;
            this.shapes.clear();
        }

        int step = sampling.step();
        int size = DistantTile.SIZE;
        int x = tile.x();
        int z = tile.z();
        if (!this.grid.read(this.world, this.section, x, z, size, size, step)) {
            return DistantSurface.empty(step);
        }

        this.west.read(this.world, this.section, x - sampling.west(), z, sampling.west(), size, sampling.west());
        this.east.read(this.world, this.section, x + size, z, sampling.east(), size, sampling.east());
        this.north.read(this.world, this.section, x, z - sampling.north(), size, sampling.north(), sampling.north());
        this.south.read(this.world, this.section, x, z + size, size, sampling.south(), sampling.south());

        DistantFace[] old = previous != null && previous.step() == step ? previous.faces() : null;
        this.faces.clear();
        int first = 0;
        for (int dz = 0; dz < size; dz += step) {
            for (int dx = 0; dx < size; dx += step) {
                this.column(tile, dx, dz, old, first);
                // Border pieces can be narrower than the voxel. They still belong to this column.
                while (old != null && first < old.length && old[first].x() < dx + step
                        && old[first].z() < dz + step && old[first].z() >= dz) {
                    first++;
                }
            }
        }

        boolean unchanged = old != null && this.faces.size() == old.length && this.faces.equals(Arrays.asList(old));
        DistantSurface surface = unchanged ? previous
                : new DistantSurface(step, this.faces.toArray(DistantFace[]::new));
        this.faces.clear();
        return surface;
    }

    /** Find the lowest adjacent surface once for the whole column, including both halves of a split face. */
    private int prepareSides(int x, int z, int ground) {
        this.sideCount = 0;
        int step = this.grid.step();
        int floor = ground - SURFACE_DEPTH;
        for (Direction direction : DIRECTIONS) {
            int nx = x + direction.getStepX() * step;
            int nz = z + direction.getStepZ() * step;
            VoxyGrid adjacent = this.grid;
            if (nx < 0 || nx >= DistantTile.SIZE) {
                adjacent = nx < 0 ? this.west : this.east;
                nx = 0;
            } else if (nz < 0 || nz >= DistantTile.SIZE) {
                adjacent = nz < 0 ? this.north : this.south;
                nz = 0;
            }

            int size = Math.min(step, adjacent.step());
            for (int offset = 0; offset < step; offset += size) {
                int dx = direction.getStepZ() == 0 ? 0 : offset;
                int dz = direction.getStepX() == 0 ? 0 : offset;
                int fx = x + dx + (direction == Direction.EAST ? step - size : 0);
                int fz = z + dz + (direction == Direction.SOUTH ? step - size : 0);
                int neighbor = adjacent.ground(nx + dx, nz + dz);
                if (neighbor >= 0) {
                    floor = Math.min(floor, neighbor);
                }
                if (this.sideCount == this.sides.size()) {
                    this.sides.add(new Side());
                }
                Side side = this.sides.get(this.sideCount++);
                side.direction = direction;
                side.grid = adjacent;
                side.nx = nx + dx;
                side.nz = nz + dz;
                side.x = fx;
                side.z = fz;
                side.size = size;
                side.ground = neighbor;
            }
        }
        return floor;
    }

    private void column(DistantTile tile, int x, int z, DistantFace @Nullable [] old, int index) {
        int top = this.grid.top(x, z);
        if (top < 0) {
            return;
        }

        int step = this.grid.step();
        int ground = this.grid.ground(x, z);
        int floor = this.prepareSides(x, z, ground);
        for (int y = top; y >= 0; y -= step) {
            long voxel = this.grid.voxel(x, y, z);
            // Below the surface, only what the sky lights: the ground under overhangs, bridges and floating islands.
            boolean deep = this.hasSkyLight && y < floor;
            if (Mapper.isAir(voxel) || deep && !this.opensToSky(y)) {
                continue;
            }
            BlockState state = this.state(voxel);
            DistantShape shape = this.shape(state);
            if (shape.isEmpty()) {
                continue;
            }

            int base = this.bottom + y;
            float lower = base + shape.bottom() * step;
            float upper = base + shape.top() * step;
            if (this.isWater(state)) {
                long above = this.grid.voxel(x, y + step, z);
                if (Mapper.isAir(above) || !this.isWater(this.state(above))) {
                    // An ocean ending at Y=63 occupies the same coarse cell as the air at Y=63.
                    if (base < this.seaLevel && upper > this.seaLevel) {
                        upper = this.seaLevel;
                    }
                    upper -= 1.0F / 9;
                }
            }
            boolean joins = TranslucentBlock.of(state).isGlass();

            int tint = NO_TINT_YET;
            for (int i = 0; i < this.sideCount; i++) {
                Side side = this.sides.get(i);
                Direction direction = side.direction;
                int ny = y + direction.getStepY() * step;
                boolean intoMissingTile = this.hasSkyLight && side.ground < 0 && ground - y >= SURFACE_DEPTH;
                if (!shape.has(direction) || ny < 0 || intoMissingTile) {
                    continue;
                }
                // Tops and bottoms meet one voxel. A coarse side can meet several finer neighbours.
                boolean horizontal = direction.getAxis() == Direction.Axis.Y;
                for (int dy = 0; dy < step; dy += side.size) {
                    float pieceBottom = horizontal ? lower : Math.max(base + dy, lower);
                    float pieceTop = horizontal ? upper : Math.min(base + dy + side.size, upper);
                    long next = side.grid.voxel(side.nx, ny + dy, side.nz);
                    if (!horizontal && pieceTop <= pieceBottom || deep && this.skyLight(next) == 0
                            || this.occluded(state, shape, next, direction)) {
                        continue;
                    }
                    if (tint == NO_TINT_YET) {
                        tint = this.tint(state, voxel, tile.x() + x, tile.z() + z);
                    }
                    int light = Mapper.getLightId(next);
                    int connections = joins ? this.connections(state, x, y, z, direction.getAxis()) : 0;
                    DistantFace face = old != null && index < old.length ? old[index] : null;
                    index++;
                    if (face == null || face.x() != side.x || face.z() != side.z || face.size() != side.size
                            || face.direction() != direction || face.state() != state || face.tint() != tint
                            || face.light() != light || face.connections() != connections
                            || Float.compare(face.bottom(), pieceBottom) != 0
                            || Float.compare(face.top(), pieceTop) != 0) {
                        face = new DistantFace(side.x, pieceBottom, side.z, side.size, direction, state, tint, light,
                                pieceTop, connections);
                    }
                    this.faces.add(face);
                }
            }
        }
    }

    /**
     * Vanilla's own culling between two blocks, which also keeps the riverbed below water: a shared water face would
     * refract a ray inside the river. Between two of the same block that fill their voxels, the face is too far away
     * to see from inside either, as in a canopy or a wall of glass.
     */
    private boolean occluded(BlockState state, DistantShape shape, long neighbor, Direction direction) {
        if (Mapper.isAir(neighbor)) {
            return false;
        }
        BlockState other = this.state(neighbor);
        DistantShape otherShape = this.shape(other);
        if (otherShape.isEmpty()) {
            return false;
        }
        if (shape.isFull() && otherShape.isFull() && other.getBlock() == state.getBlock()) {
            return true;
        }
        return !Block.shouldRenderFace(state, other, direction);
    }

    /**
     * One bit for each of the eight voxels around this one in the plane of a face, row by row, with columns along the
     * axis after {@code axis} and rows along the one after that, as {@code TranslucentMaterials.connections} has them.
     * Voxels in the next tile count as another block.
     */
    private int connections(BlockState state, int x, int y, int z, Direction.Axis axis) {
        int step = this.grid.step();
        int columnAxis = (axis.ordinal() + 1) % 3;
        int rowAxis = (axis.ordinal() + 2) % 3;
        int connections = 0;
        int bit = 1;
        for (int row = -1; row <= 1; row++) {
            for (int column = -1; column <= 1; column++) {
                if (row == 0 && column == 0) {
                    continue;
                }

                Arrays.fill(this.offset, 0);
                this.offset[columnAxis] = column * step;
                this.offset[rowAxis] = row * step;
                int nx = x + this.offset[0];
                int nz = z + this.offset[2];
                if (nx >= 0 && nx < DistantTile.SIZE && nz >= 0 && nz < DistantTile.SIZE) {
                    long voxel = this.grid.voxel(nx, y + this.offset[1], nz);
                    if (!Mapper.isAir(voxel) && this.state(voxel).getBlock() == state.getBlock()) {
                        connections |= bit;
                    }
                }
                bit <<= 1;
            }
        }
        return connections;
    }

    /** Whether sky light reaches any of the voxels that the sides of this one face. */
    private boolean opensToSky(int y) {
        int step = this.grid.step();
        for (int i = 0; i < this.sideCount; i++) {
            Side side = this.sides.get(i);
            int ny = y + side.direction.getStepY() * step;
            for (int dy = 0; dy < step; dy += side.size) {
                if (this.skyLight(side.grid.voxel(side.nx, ny + dy, side.nz)) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private int skyLight(long voxel) {
        return Mapper.getLightId(voxel) & 0xF;
    }

    private BlockState state(long voxel) {
        return this.world.getMapper().getBlockStateFromBlockId(Mapper.getBlockId(voxel));
    }

    private DistantShape shape(BlockState state) {
        return this.shapes.computeIfAbsent(state, key -> DistantShape.of(key, this.models.get(key)));
    }

    /** Water and what else is tagged as water, but not a block that only stands in it, for the shape of its surface. */
    private boolean isWater(BlockState state) {
        return this.shape(state) == DistantShape.FLUID && state.getFluidState().is(FluidTags.WATER);
    }

    /** As 0xRRGGBB at world position {@code x}, {@code z}; the map colour where Voxy doesn't know the biome. */
    private int tint(BlockState state, long voxel, int x, int z) {
        int id = Mapper.getBiomeId(voxel);
        Biome biome = this.biomeById.get(id);
        if (biome == null) {
            Mapper.BiomeEntry[] entries = this.world.getMapper().getBiomeEntries();
            if (id >= entries.length || entries[id] == null) {
                return state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
            }
            biome = this.biomes.getValue(Identifier.parse(entries[id].biome));
            if (biome == null) {
                return state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
            }
            this.biomeById.put(id, biome);
        }
        return this.tints.color(state, biome, x, z);
    }
}
