package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionUpload;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Terrain beyond vanilla's render distance, traced from what Voxy has stored. Opens the Voxy world of the dimension
 * that the player is in, mods' own included, while the setting is on, and hands this frame's meshes to the TLAS. What
 * can't run stays off and says why.
 */
public final class DistantTerrain implements AutoCloseable {
    public static final int MIN_CHUNKS = 8;
    /** MAX_DISTANCE in ray_traversal.slang is 4096 blocks. */
    public static final int MAX_CHUNKS = 256;
    /** Up to where voxels are as wide as a block. */
    public static final int MIN_DETAIL_BLOCKS = 256;
    public static final int MAX_DETAIL_BLOCKS = 1024;

    /** Meshes and triangles in the TLAS and GPU bytes of all resident meshes, excluding shared scratch. */
    public record Stats(int meshCount, long triangleCount, long bytes) {
    }

    private final DistantMeshBuilder builder;
    private final MaterialClassifier materials;
    private final FoliageClassifier foliage;
    /** The only thread that reads Voxy's database. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Sunflower distant terrain").factory());
    /** Makes the contents of the meshes, beside the reads so that neither waits for the other. */
    private final ExecutorService meshWorker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Sunflower distant meshes").factory());
    /** Why it can't run in this game at all, or null. */
    private final @Nullable String missing;
    /** Why it doesn't run in this level, or null. */
    private @Nullable String problem;
    private @Nullable ClientLevel level;
    /** Null while off, like {@link #tiles}. */
    private @Nullable VoxyWorld world;
    private @Nullable DistantTiles tiles;
    /** The save that the last world lies in, or null on a server. */
    private @Nullable Path save;
    /** Done once the last world is closed. Voxy can't open its files twice. */
    private CompletableFuture<Void> closing = CompletableFuture.completedFuture(null);
    private long revision;
    /** Vanilla's render distance in blocks, the least that fog keeps. */
    private int vanillaBlocks;

    public DistantTerrain(SunflowerVulkanContext ctx, MaterialClassifier materials, FoliageClassifier foliage) {
        this.builder = new DistantMeshBuilder(ctx);
        this.materials = materials;
        this.foliage = foliage;
        Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer("voxy");
        this.missing = mod.isPresent() && mod.get().getMetadata().containsCustomValue("sunflower_storage")
                ? null : "Requires the Voxy storage companion";
    }

    /** Vanilla received this column. */
    public void load(ClientLevel level, ChunkPos pos) {
        if (this.world != null && this.level == level) {
            this.world.load(pos);
        }
    }

    /** What Voxy has stored of this column is out of date. */
    public void blockChanged(@Nullable ClientLevel level, BlockPos pos) {
        if (this.world != null && this.level == level) {
            this.world.blockChanged(ChunkPos.containing(pos));
        }
    }

    /** Vanilla is about to drop this column, which Voxy takes a snapshot of. */
    public void unload(ClientLevel level, LevelChunk chunk) {
        if (this.world != null && this.level == level) {
            this.world.unload(chunk);
        }
    }

    public @Nullable String whyNot() {
        if (this.missing != null) {
            return this.missing;
        }
        if (this.problem != null) {
            return this.problem;
        }
        return this.tiles != null ? this.tiles.problem() : null;
    }

    public String status() {
        if (!SunflowerConfig.HANDLER.instance().distantTerrain) {
            return this.closing.isDone() ? "Off" : "Storing chunks";
        }
        String reason = this.whyNot();
        if (reason != null) {
            return reason;
        }
        List<DistantMesh> meshes = this.meshes();
        String status = meshes.isEmpty() ? "Waiting for Voxy terrain"
                : meshes.size() + " meshes, up to " + this.renderDistanceBlocks() / 16 + " chunks";
        Float progress = this.world == null ? null : this.world.saveProgress();
        return progress == null ? status : status + ", " + Math.round(progress * 100) + "% of the save read";
    }

    /** Valid until the next update. */
    public List<DistantMesh> meshes() {
        return this.tiles != null ? this.tiles.meshes() : List.of();
    }

    public Stats stats() {
        List<DistantMesh> visible = this.meshes();
        long triangles = 0;
        for (DistantMesh mesh : visible) {
            triangles += mesh.triangleCount;
        }
        long bytes = this.tiles == null ? 0 : this.tiles.meshBytes();
        return new Stats(visible.size(), triangles, bytes);
    }

    /** Number of geometry records to reserve for the current meshes in the TLAS. */
    public int recordCount() {
        return this.tiles != null ? this.tiles.recordCount() : 0;
    }

    /** Changes whenever {@link #meshes} or any of their BLASes do. */
    public long revision() {
        return this.revision;
    }

    /** How far the scene reaches, which fog follows: as far as the meshes, and at least vanilla's render distance. */
    public int renderDistanceBlocks() {
        return this.tiles != null ? Math.max(this.vanillaBlocks, this.tiles.reachBlocks()) : this.vanillaBlocks;
    }

    /** Opens or closes the Voxy world as the setting and the level change, and follows the camera. */
    public void beginFrame(ClientLevel level, Vec3 camera, int vanillaChunks) {
        this.vanillaBlocks = vanillaChunks * 16;
        if (this.missing != null) {
            return;
        }
        if (level != this.level) {
            this.clear();
            this.level = level;
        }

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (!config.distantTerrain) {
            this.closeTiles();
            return;
        }
        if (this.tiles == null) {
            if (this.problem != null || !this.closing.isDone()) {
                return;
            }
            IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
            this.save = server == null ? null : absolute(server.getWorldPath(LevelResource.ROOT));
            ChunkPos center = ChunkPos.containing(BlockPos.containing(camera));
            try {
                this.world = new VoxyWorld(level, center, vanillaChunks);
                this.tiles = new DistantTiles(this.world, this.worker, this.meshWorker, this.builder, this.materials,
                        this.foliage);
            } catch (RuntimeException | LinkageError failure) {
                this.problem = "Voxy could not open this world. See the log for details";
                Sunflower.LOGGER.warn(this.problem, failure);
                return;
            }
            if (config.distantTerrainWholeSave) {
                this.world.readSave(center);
            }
        }

        this.world.capture();
        int chunks = Math.clamp(config.distantTerrainRadius, MIN_CHUNKS, MAX_CHUNKS);
        int detail = Math.clamp(config.distantTerrainDetail, MIN_DETAIL_BLOCKS, MAX_DETAIL_BLOCKS);
        this.tiles.beginFrame(camera, chunks * 16, detail, vanillaChunks);
    }

    /** After vanilla's section builds and before the barrier for the TLAS. */
    public void update(VkCommandBuffer cb, SectionBlasManager sections, SectionUpload upload) {
        boolean changed = this.builder.compactReady(cb);
        if (this.tiles != null) {
            // Once vanilla compiles everything anew, nothing tells that there used to be something in them.
            for (long section : sections.coverage().newlyEmptied()) {
                this.world.renew(SectionPos.of(section).chunk());
            }
            changed |= this.tiles.update(sections, upload);
        }
        this.builder.record(cb, upload);
        if (changed) {
            this.revision++;
        }
    }

    /** Lets go of the Voxy world, its meshes and what made it fail, but keeps the level. */
    private void closeTiles() {
        if (this.tiles != null) {
            this.tiles.close();
            this.tiles = null;
            this.world.captureRest();
            this.closing = CompletableFuture.runAsync(this.world::close, this.worker).exceptionally(failure -> {
                Sunflower.LOGGER.warn("Voxy could not close its world", failure);
                return null;
            });
            this.world = null;
            this.revision++;
        }
        this.builder.clear();
        this.problem = null;
    }

    public void clear() {
        this.closeTiles();
        this.level = null;
    }

    /** Waits until the last world is stored and its files are closed, if they lie in this save. */
    public void finishClosing(Path save) {
        if (absolute(save).equals(this.save)) {
            this.closing.join();
        }
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    @Override
    public void close() {
        this.clear();
        this.closing.join();
        this.worker.shutdown();
        this.meshWorker.shutdown();
        this.builder.close();
    }
}
