package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.data.GreedyMesh;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.distant.DistantMesh;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.distant.VoxyBorders;
import com.synsenetwork.sunflower.client.scene.distant.VoxyBuildings;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.OverlappingFileLockException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Let Voxy save the forest, then shrink vanilla's view so its unloaded hills can only come from the database. */
final class DistantTerrainScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final int DISTANT_TICKS = 60;
    private static final int MAX_READING_TICKS = 2400;

    DistantTerrainScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void terrain() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.arrive("14.823 110 58.499 -72.3 14");
        this.screenshot("distant_reference");

        // A pool on a four-tile junction, outside the forest view. Its water and floor have no internal walls.
        this.visit("56 126 -56 180 38");
        this.run("fill 47 47 -81 80 62 -48 stone");
        for (int y = 63; y < 159; y += 24) {
            this.run("fill 48 " + y + " -80 79 " + (y + 23) + " -49 air");
        }
        this.run("fill 48 48 -80 79 62 -49 water");

        this.run("setblock 70 48 -60 seagrass");
        this.run("setblock 72 48 -60 kelp");

        // Tall trees on Faldokar left holes below the canopy. Both leaves and solid branches stand above the pool.
        this.run("fill 48 104 -80 63 111 -65 spruce_leaves[persistent=true]");
        this.run("fill 48 96 -76 63 99 -73 spruce_log[axis=x]");

        // Blocks that aren't cubes, on their own in the air above the pool, for VoxyBuildings.
        this.run("fill 66 140 -58 67 140 -58 tinted_glass");
        this.run("setblock 69 140 -58 stone_slab[type=bottom]");
        this.run("setblock 71 140 -58 oak_stairs");
        this.run("fill 66 140 -55 70 140 -55 stone");
        this.run("fill 67 140 -55 69 140 -55 glass_pane[east=true,west=true]");
        this.run("setblock 72 140 -52 oak_fence[east=true]");
        this.run("setblock 73 140 -52 oak_fence[east=true,west=true]");
        this.run("setblock 74 140 -52 oak_fence[west=true]");
        this.run("setblock 76 140 -58 iron_chain");
        this.run("setblock 78 140 -58 cobweb");
        this.run("setblock 78 139 -55 grass_block[snowy=true]");
        this.run("setblock 78 140 -55 snow");
        this.run("fill 66 139 -50 69 139 -50 farmland");
        this.run("fill 66 140 -50 67 140 -50 wheat[age=7]");
        this.run("setblock 71 139 -50 grass_block");
        this.run("setblock 75 139 -50 grass_block");
        this.run("setblock 75 140 -50 pink_petals[flower_amount=4]");
        this.run("setblock 77 140 -50 oak_pressure_plate");
        this.run("setblock 73 140 -55 glass_pane[east=true,west=true]");
        this.run("setblock 74 140 -55 glass_pane[south=true,west=true]");
        this.run("setblock 71 140 -50 short_grass");
        this.run("setblock 78 139 -50 dirt");
        this.run("setblock 78 140 -50 cornflower");
        this.run("setblock 73 140 -50 stone");
        this.run("setblock 73 141 -49 stone");
        this.run("setblock 73 140 -49 vine[north=true,up=true]");

        // A two-material wall, later seen beyond vanilla's render distance from the south.
        this.run("fill 0 160 -112 15 167 -112 red_concrete");
        this.run("fill 0 168 -112 15 175 -112 blue_concrete");
        this.arrive("14.823 110 58.499 -72.3 14");

        // Start after the initial loads so the cache has to include the ring that vanilla never compiles.
        this.configure(config -> {
            config.distantTerrain = true;
            config.distantTerrainDetail = DistantTerrain.MIN_DETAIL_BLOCKS;
        });
        this.context.waitTicks(2 * DISTANT_TICKS);
        this.arrive("14.823 145 58.499 -72.3 14");
        this.setRenderDistance(4);
        // Reopen the database so only saved voxels can supply the distant forest. Chunks of the save replace those of the
        // last time, and the server hasn't written the wall yet.
        this.world.getServer().runOnServer(server -> server.saveAllChunks(true, true, true));
        this.close();
        this.openSave();
        this.screenshot("distant_before");
        this.context.runOnClient(client -> new VoxyBorders().check(client.level));
        this.context.runOnClient(client -> new VoxyBuildings().check(client.level));
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        BufferedImage before = this.picture("distant_albedo_before");

        this.configure(config -> config.distantTerrain = true);
        for (int attempt = 0; attempt < 30; attempt++) {
            if (this.context.computeOnClient(
                    client -> SunflowerRenderer.instance().scene.distantTerrain.meshes().size()) >= 8) {
                break;
            }
            this.context.waitTicks(10);
        }
        this.context.waitTicks(40);

        // The top corner samples the albedo view's flat sky colour. Fog cannot change it.
        BufferedImage after = this.picture("distant_albedo_forest");
        int sky = before.getRGB(0, 0);
        int added = 0;
        for (int y = 0; y < after.getHeight(); y++) {
            for (int x = 0; x < after.getWidth(); x++) {
                if (before.getRGB(x, y) == sky && after.getRGB(x, y) != sky) {
                    added++;
                }
            }
        }
        if (added < after.getWidth() * after.getHeight() / 100) {
            throw new AssertionError("Distant hills covered less than 1% of the picture");
        }

        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("distant_forest");
        this.arrive("14.823 110 58.499 -72.3 14");
        this.screenshot("distant_near");
        this.context.runOnClient(client -> {
            DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
            for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
                if (terrain.meshes().stream().noneMatch(mesh -> mesh.layers().stream()
                        .anyMatch(geometry -> geometry.layer() == layer))) {
                    throw new AssertionError("Missing distant layer " + layer);
                }
            }
            if (terrain.meshes().size() < 8) {
                throw new AssertionError("Missing distant terrain: " + terrain.status());
            }

            // The scene counts only visible triangles, but also owns vertices and meshes hidden by full detail.
            DistantTerrain.Stats stats = terrain.stats();
            long visibleBytes = terrain.meshes().stream().mapToLong(mesh -> mesh.structure().sizeBytes).sum();
            if (stats.meshCount() != terrain.meshes().size() || stats.triangleCount() <= 0
                    || stats.bytes() <= visibleBytes) {
                throw new AssertionError("Missing distant geometry in diagnostics: " + stats);
            }
        });

        // A resource reload gives the atlas new coordinates, which meshes built before it would still sample.
        Set<DistantMesh> beforeReload = this.context.computeOnClient(
                client -> Set.copyOf(SunflowerRenderer.instance().scene.distantTerrain.meshes()));
        CompletableFuture<Void> reload = this.context.computeOnClient(client -> client.reloadResourcePacks());
        this.context.waitFor(client -> reload.isDone());
        this.context.waitTicks(DISTANT_TICKS);
        this.context.runOnClient(client -> {
            List<DistantMesh> meshes = SunflowerRenderer.instance().scene.distantTerrain.meshes();
            if (meshes.size() < 8 || meshes.stream().anyMatch(beforeReload::contains)) {
                throw new AssertionError("Distant meshes weren't rebuilt after a resource reload: " + meshes.size());
            }
        });
        this.screenshot("distant_reloaded");
        this.joinedWall();
        this.clearedSection();

        this.arrive("64 255 52 180 59");
        this.screenshot("distant_pool");

        // With four chunks of full detail, a whole tile can be covered and then exposed during one flight.
        this.flyOverPool(-56);

        // Cross a tile boundary with reads in flight. Full chunks follow the camera.
        this.arrive("81 115 58 -72.3 14");
        this.screenshot("distant_moved");
        // Read the same saved forest in the two coarser mip levels from negative world coordinates.
        for (int distance : new int[]{240, 520}) {
            // Fill the intervening chunks too. A direct teleport leaves an unvisited gap in the cache.
            if (distance == 520) {
                this.arrive("-335 172 58 -90 10");
                this.arrive("-430 172 58 -90 10");
            }
            this.arrive("-" + distance + " 172 58 -90 10");
            this.screenshot("distant_far_" + distance);
            this.context.runOnClient(client -> {
                DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
                int records = terrain.meshes().stream().mapToInt(mesh -> mesh.layers().size()).sum();
                if (records != terrain.recordCount()) {
                    throw new AssertionError("Expected " + records + " distant records, got " + terrain.recordCount());
                }
                if (terrain.meshes().stream().noneMatch(mesh -> mesh.tile().x() == 64 && mesh.tile().z() == 64)) {
                    throw new AssertionError("Saved forest missing from x = -" + distance + ": " + terrain.status());
                }
            });
        }

        // From 520 blocks away the forest consists of 4 blocks wide voxels, and of single blocks at the finest detail.
        long coarse = this.triangles();
        this.configure(config -> config.distantTerrainDetail = DistantTerrain.MAX_DETAIL_BLOCKS);
        this.context.waitTicks(2 * DISTANT_TICKS);
        this.screenshot("distant_far_520_fine");
        long fine = this.triangles();
        if (fine < 2 * coarse) {
            throw new AssertionError("Finer distant terrain has " + fine + " triangles against " + coarse);
        }
        this.configure(config -> config.distantTerrainDetail = DistantTerrain.MIN_DETAIL_BLOCKS);
        this.context.waitTicks(DISTANT_TICKS);

        // The live slider drops the forest at short range and loads it beyond the original 64 chunks.
        this.configure(config -> config.distantTerrainRadius = 8);
        this.settle();
        this.context.runOnClient(client -> {
            DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
            if (terrain.meshes().stream().anyMatch(mesh -> mesh.tile().x() >= 0)) {
                throw new AssertionError("Out-of-range Voxy tiles survived lowering the distance");
            }
        });
        this.configure(config -> config.distantTerrainRadius = 256);
        for (int distance : new int[]{1120, 2200}) {
            this.arrive("-" + distance + " 200 58 -90 6");
            this.context.runOnClient(client -> {
                DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
                if (terrain.meshes().stream().noneMatch(mesh -> mesh.tile().x() == 64 && mesh.tile().z() == 64)) {
                    throw new AssertionError("Forest missing from x = -" + distance + ": " + terrain.status());
                }
            });
        }

        // Repeat at the largest radius with a larger ring of full-detail chunks.
        this.setRenderDistance(12);
        this.flyOverPool(72);
        this.wholeSave();
        this.otherDimensions();

        this.configure(config -> {
            config.distantTerrain = false;
            config.distantTerrainRadius = 64;
            config.distantTerrainDetail = 512;
        });
        this.settle();
        this.context.runOnClient(client -> {
            if (!SunflowerRenderer.instance().scene.distantTerrain.meshes().isEmpty()) {
                throw new AssertionError("Distant meshes survived switching the effect off");
            }
        });
        this.run("gamemode creative @a");
        this.toggleHud();
    }

    /**
     * Greedy meshing joins the faces of the two-colored wall as it comes from the reopened database, so the wireframe
     * shows a single diagonal across both colors. The water of the forest is joined in its own layer, and
     * its leaves keep their faces.
     */
    private void joinedWall() {
        this.arrive("8 166.38 20 180 0");
        this.configure(config -> config.debugView = DebugView.WIREFRAME);
        this.settle();
        this.context.runOnClient(client -> {
            SunflowerRenderer renderer = SunflowerRenderer.instance();
            SectionPos wall = SectionPos.of(0, 10, -7);
            SectionBlasManager sections = renderer.scene.sections;
            for (int i = 0; i < sections.instanceCount(); i++) {
                if (wall.equals(SectionPos.of(sections.instance(i).origin()))) {
                    throw new AssertionError("Vanilla still covers the saved wall");
                }
            }

            boolean joined = false;
            Set<ChunkSectionLayer> joinedLayers = EnumSet.noneOf(ChunkSectionLayer.class);
            for (DistantMesh mesh : renderer.scene.distantTerrain.meshes()) {
                for (int i = 0; i < mesh.layers().size(); i++) {
                    if (mesh.faceMapAddress(i) == 0) {
                        continue;
                    }
                    ChunkSectionLayer layer = mesh.layers().get(i).layer();
                    joinedLayers.add(layer);
                    if (layer == ChunkSectionLayer.SOLID && mesh.tile().x() == 0 && mesh.tile().z() == -128
                            && (mesh.section() == null || wall.equals(mesh.section()))) {
                        joined = true;
                    }
                }
            }
            if (!joined) {
                throw new AssertionError("No joined solid faces on the distant wall's tile");
            }
            if (!joinedLayers.equals(GreedyMesh.LAYERS)) {
                throw new AssertionError("Distant layers with joined faces: " + joinedLayers);
            }
        });

        BufferedImage wall = this.picture("distant_wireframe");
        int x = wall.getWidth() / 2;
        int y = wall.getHeight() / 2;
        int offset = wall.getHeight() / 60;
        int top = wall.getRGB(x, y - offset);
        int bottom = wall.getRGB(x, y + offset);
        if ((top & 255) <= (top >> 16 & 255) || (bottom >> 16 & 255) <= (bottom & 255)) {
            throw new AssertionError("Distant wall lost the blue and red faces");
        }
        int edges = this.joinedEdges(wall, y, x - offset, x + offset + 1);
        if (edges != 1) {
            throw new AssertionError("Expected one cyan diagonal through the distant wall, got " + edges);
        }
        this.configure(config -> config.debugView = DebugView.NONE);
    }

    /**
     * Voxy only hears of most changed blocks when their chunk goes, but what the player has taken away must not come
     * back, even if vanilla compiles all sections anew.
     */
    private void clearedSection() {
        SectionPos wall = SectionPos.of(0, 10, -7);
        this.arrive("8 166.38 -80 180 0");
        this.run("fill 0 160 -112 15 175 -112 air");
        this.settle();
        this.screenshot("distant_cleared");
        this.assertCleared(wall);
        this.context.runOnClient(client -> client.levelExtractor.allChanged());
        this.context.waitTicks(DISTANT_TICKS);
        this.assertCleared(wall);
    }

    private void assertCleared(SectionPos wall) {
        this.context.runOnClient(client -> {
            DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
            if (terrain.meshes().stream().anyMatch(mesh -> wall.equals(mesh.section()))) {
                throw new AssertionError("Distant terrain shows a wall that has been taken away");
            }
        });
    }

    /**
     * The client only hears of the tower through the save. That is read to the end, also after closing Voxy's world in
     * the middle of it, and later on read again where it has changed, even from a chunk of before 1.18.
     */
    private void wholeSave() {
        this.saveTower("stone");
        this.arrive("56 190 72 0 0");
        if (this.context.computeOnClient(client -> this.showsTower())) {
            throw new AssertionError("The client has received the tower");
        }

        this.close();
        this.open();
        this.context.waitFor(client -> this.isReadingSave());
        this.close();
        this.open();
        this.context.waitFor(client -> this.showsTower() && !this.isReadingSave(), MAX_READING_TICKS);

        this.close();
        this.saveTower("gold_block");
        this.makeTowerOld();
        this.open();
        this.context.waitFor(client -> this.showsTower() && !this.isReadingSave(), MAX_READING_TICKS);
        this.context.waitTicks(DISTANT_TICKS);
        this.assertTower("distant_whole_save", "The tower that was changed in the save is missing");
    }

    private void saveTower(String block) {
        this.run("forceload add 48 576");
        this.world.getServer().runOnServer(server -> server.overworld().getChunk(3, 36));
        this.run("fill 48 130 576 63 249 591 " + block);
        this.world.getServer().runOnServer(server -> server.saveAllChunks(true, true, true));
        this.run("forceload remove 48 576");
    }

    /** Turns the saved chunk with the tower into what vanilla's upgrade makes of one from before 1.18. */
    private void makeTowerOld() {
        ChunkPos pos = new ChunkPos(3, 36);
        this.context.waitFor(client -> !client.getSingleplayerServer().overworld().hasChunk(pos.x(), pos.z()));
        this.world.getServer().runOnServer(server -> {
            ChunkMap storage = server.overworld().getChunkSource().chunkMap;
            CompoundTag chunk = storage.read(pos).join().orElseThrow();
            CompoundTag belowZero = new CompoundTag();
            belowZero.putString("target_status", "minecraft:spawn");
            chunk.put("below_zero_retrogen", belowZero);
            chunk.putString("Status", "minecraft:empty");
            storage.write(pos, chunk).join();
        });
    }

    /** Voxy's world goes on closing in the background. */
    private void close() {
        this.context.waitFor(client -> SunflowerRenderer.instance().scene.distantTerrain.stats().bytes() > 0);
        this.configure(config -> config.distantTerrain = false);
        this.context.waitFor(client -> SunflowerRenderer.instance().scene.distantTerrain.stats().bytes() == 0);
    }

    private void open() {
        this.context.waitFor(client -> SunflowerRenderer.instance().scene.distantTerrain.status().equals("Off"));
        this.configure(config -> config.distantTerrain = true);
    }

    private boolean isReadingSave() {
        return SunflowerRenderer.instance().scene.distantTerrain.status().endsWith("of the save read");
    }

    private boolean showsTower() {
        return SunflowerRenderer.instance().scene.distantTerrain.meshes().stream()
                .anyMatch(mesh -> mesh.tile().x() == 0 && mesh.tile().z() == 576);
    }

    /** Whether there is gold in the middle of the picture. */
    private void assertTower(String name, String failure) {
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        BufferedImage picture = this.picture(name);
        this.configure(config -> config.debugView = DebugView.NONE);

        int gold = picture.getRGB(picture.getWidth() / 2, picture.getHeight() / 2);
        int red = gold >> 16 & 255;
        int blue = gold & 255;
        if (red < 200 || blue > 150) {
            throw new AssertionError(failure + ": " + Integer.toHexString(gold));
        }
    }

    /**
     * Every dimension has a Voxy world of its own. The Nether and the End have no sky light, so everything exposed
     * counts there, the caves under the Nether's roof too. What was built right before leaving the overworld has to be
     * there for someone who comes back elsewhere.
     */
    private void otherDimensions() {
        this.run("fill 48 130 50 63 169 65 gold_block");
        this.settle();

        for (String[] place : new String[][]{{"the_nether", "-96 94 -96 315 4"}, {"the_end", "70 80 0 90 5"}}) {
            this.goToDimension(place[0], place[1]);
            this.settle();
            // Let Voxy copy the loaded chunks, then shrink vanilla's view so the ring beyond it can only be distant.
            this.context.waitTicks(200);
            this.setRenderDistance(4);
            for (int attempt = 0; attempt < 30; attempt++) {
                int meshes = this.context.computeOnClient(
                        client -> SunflowerRenderer.instance().scene.distantTerrain.meshes().size());
                if (meshes >= 8) {
                    break;
                }
                this.context.waitTicks(10);
            }
            this.screenshot("distant_" + place[0]);
            this.context.runOnClient(client -> {
                DistantTerrain terrain = SunflowerRenderer.instance().scene.distantTerrain;
                if (terrain.whyNot() != null || terrain.meshes().size() < 8) {
                    throw new AssertionError("No distant terrain in " + place[0] + ": " + terrain.status());
                }
            });
            this.setRenderDistance(12);
        }

        this.goToDimension("overworld", "-240 150 58 -90 0");
        this.settle();
        this.context.waitTicks(2 * DISTANT_TICKS);
        this.assertTower("distant_tower", "The tower built before leaving is missing");
    }

    private long triangles() {
        return this.context.computeOnClient(
                client -> SunflowerRenderer.instance().scene.distantTerrain.stats().triangleCount());
    }

    /** Voxy closes in the background, but whoever opens its save may be about to delete it. */
    private void openSave() {
        String save = this.world.getWorldSave().getSaveDirectory().getFileName().toString();
        this.context.runOnClient(client -> {
            try (LevelStorageSource.LevelStorageAccess access = client.getLevelSource().createAccess(save)) {
                throw new AssertionError("Opened the save of the running world: " + access.getLevelId());
            } catch (OverlappingFileLockException isRunning) {
                // Only after the wait for Voxy does vanilla see that the world is running.
                String status = SunflowerRenderer.instance().scene.distantTerrain.status();
                if (!status.equals("Off")) {
                    throw new AssertionError("Voxy's files are still open: " + status);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    /** Voxy saves chunks and Sunflower builds distant tiles in the background, and neither tells when it is done. */
    private void arrive(String pose) {
        this.goTo(NOON, pose);
        this.settle();
        this.context.waitTicks(DISTANT_TICKS);
    }

    private void setRenderDistance(int chunks) {
        this.context.runOnClient(client -> {
            client.options.renderDistance().set(chunks);
            client.options.broadcastOptions();
        });
        this.context.waitTicks(DISTANT_TICKS);
    }

    /** Fly backwards across the unload boundary and return. A settled picture misses a one-frame gap. */
    private void flyOverPool(int startZ) {
        this.arrive("56 126 " + startZ + " 180 38");
        DistantTerrainScenes.Flight flight = new Flight();
        this.context.runOnClient(client -> LevelRenderEvents.BEFORE_RENDER_PASS.register(context -> flight.observe()));
        for (int z = startZ + 4; z <= startZ + 132; z += 4) {
            this.run("tp @a 56 126 " + z + " 180 38");
            this.context.waitTicks(2);
        }
        this.context.waitTicks(20);
        for (int z = startZ + 128; z >= startZ; z -= 4) {
            this.run("tp @a 56 126 " + z + " 180 38");
            this.context.waitTicks(2);
        }
        this.context.waitTicks(30);
        this.context.runOnClient(client -> flight.finish());
    }

    /** Check the pool's southwest section on every rendered frame, including frames between game ticks. */
    private static final class Flight {
        private final SectionPos pool = SectionPos.of(3, 3, -4);
        private final LongSet coverage = new LongOpenHashSet();
        private boolean finished;
        private int full;
        private int distant;
        private int missing;
        private int duplicate;
        private boolean returned;

        private void observe() {
            if (this.finished) {
                return;
            }

            SunflowerRenderer renderer = SunflowerRenderer.instance();
            SectionBlasManager sections = renderer.scene.sections;
            // Every kind shares its section's coverage, even when a replacement has fewer kinds.
            this.coverage.clear();
            boolean vanilla = false;
            for (int i = 0; i < sections.instanceCount(); i++) {
                SectionBlas section = sections.instance(i);
                this.coverage.add(SectionPos.asLong(section.origin()));
                if (section.kind() == SectionBlas.Kind.TRANSLUCENT
                        && this.pool.equals(SectionPos.of(section.origin()))) {
                    vanilla = true;
                }
            }
            if (!this.coverage.equals(sections.coverage().positions())) {
                throw new AssertionError("Full-detail coverage differs from the section BLASes");
            }

            boolean stored = false;
            for (DistantMesh mesh : renderer.scene.distantTerrain.meshes()) {
                if (mesh.section() != null && this.coverage.contains(mesh.section().asLong())) {
                    throw new AssertionError("Distant mesh overlaps full detail at " + mesh.section());
                }
                if (mesh.tile().x() == 0 && mesh.tile().z() == -64 && mesh.translucent()
                        && (mesh.section() == null || this.pool.equals(mesh.section()))) {
                    stored = true;
                }
            }

            if (vanilla && stored) {
                this.duplicate++;
            } else if (vanilla) {
                this.full++;
                this.returned = this.distant > 0;
            } else if (stored) {
                this.distant++;
                this.returned = false;
            } else {
                this.missing++;
            }
        }

        private void finish() {
            this.finished = true;
            String counts = "Pool flight frames: full=" + this.full + " distant=" + this.distant
                    + " missing=" + this.missing + " duplicate=" + this.duplicate;
            LOGGER.info(counts);
            if (!this.returned || this.full == 0 || this.distant == 0 || this.missing != 0 || this.duplicate != 0) {
                throw new AssertionError(counts);
            }
        }
    }
}
