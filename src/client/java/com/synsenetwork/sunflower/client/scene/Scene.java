package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.data.FoliageWind;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.light.BlockEmitters;
import com.synsenetwork.sunflower.client.scene.light.EntityLights;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionUpload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.world.phys.Vec3;

/**
 * Everything in the world that rays can hit, and the lights in it. Vanilla's mesh workers and its walk over the
 * entities fill it, and {@link #record} brings what is new to the GPU and builds the acceleration structures over it.
 * Render thread only, except for {@link #foliageClassifier}, {@link #materials}, and the queue in {@link #sections} and
 * {@link #lights}.
 */
public final class Scene implements AutoCloseable {
    public final TextureTable textures;
    /** Safe to ask from any thread. */
    public final FoliageClassifier foliageClassifier = new FoliageClassifier();
    /** Its blocks are safe to look up from any thread. */
    public final MaterialClassifier materials = new MaterialClassifier();
    public final SectionBlasManager sections;
    public final WavingFoliage foliage;
    public final DistantTerrain distantTerrain;
    /** Entities, block entities, moving blocks, particles and the player's hands. */
    public final DynamicScene dynamic;
    public final TlasBuilder tlas;
    /** The lights of entities and explosions. */
    public final EntityLights entityLights;
    public final LightGrid lights;
    private final SectionUpload upload;

    public Scene(Gpu gpu) {
        this.textures = new TextureTable(gpu);
        this.sections = new SectionBlasManager(gpu);
        this.foliage = new WavingFoliage(gpu);
        this.distantTerrain = new DistantTerrain(gpu, this.materials, this.foliageClassifier);
        this.dynamic = new DynamicScene(gpu, this.textures, this.materials);
        this.tlas = new TlasBuilder(gpu);

        BlockEmitters blockEmitters = new BlockEmitters();
        this.entityLights = new EntityLights(blockEmitters);
        this.lights = new LightGrid(gpu, blockEmitters, this.entityLights);
        this.upload = new SectionUpload(gpu);
    }

    /**
     * Starts this frame's dynamic scene. Vanilla submits its features before any GPU work, so everything captured
     * from here on is traced in the same frame.
     */
    @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
    public void beginCapture(LevelRenderState state) {
        Minecraft minecraft = Minecraft.getInstance();
        AbstractTexture atlas = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        this.textures.beginFrame(atlas.getTextureView());

        this.dynamic.beginFrame(state.cameraRenderState.pos,
                state.cameraRenderState.isFirstPerson ? minecraft.getCameraEntity() : null);
    }

    /**
     * Follows what the CPU alone knows of the world. Has to come before the frame's uniforms are written.
     *
     * @param showsPlayer       whether the light in the player's hands shines
     * @param playerTurnDegrees how far the photo mode has turned the player, and that light with them
     */
    public void beginFrame(LevelRenderState state, boolean showsPlayer, float playerTurnDegrees) {
        Minecraft minecraft = Minecraft.getInstance();
        this.lights.update(minecraft.player, minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false),
                showsPlayer, playerTurnDegrees);
        this.distantTerrain.beginFrame(minecraft.level, state.cameraRenderState.pos,
                minecraft.options.getEffectiveRenderDistance());
        this.foliage.beginFrame(state);
    }

    /** Uploads what has changed in the world and builds the acceleration structures over it. */
    public void record(GpuCommands commands, FoliageWind wind, Vec3 camera) {
        this.upload.beginFrame(commands);
        this.lights.record(this.upload, camera);
        this.sections.update(commands, camera, this.upload);
        this.distantTerrain.update(commands, this.sections, this.upload);
        this.upload.endFrame();
        commands.mark(Section.GEOMETRY, "terrain");
        this.foliage.update(commands, this.sections, wind, camera);
        commands.mark(Section.GEOMETRY, "foliage");
        this.dynamic.build(commands);
        commands.mark(Section.GEOMETRY, "dynamic geometry");

        commands.barriers.buildToBuild();
        this.tlas.build(commands, this.sections, this.foliage, this.distantTerrain, this.dynamic, camera);
        commands.mark(Section.GEOMETRY, "acceleration structures");
    }

    /** Grows with everything that is still loaded and built while the world itself stands still. */
    public long revision() {
        return this.sections.revision() + this.distantTerrain.revision() + this.foliage.revision()
                + this.textures.revision() + this.lights.revision();
    }

    public SectionBlasManager.Stats sectionStats() {
        return this.sections.stats(this.upload);
    }

    /** Forgets the world. {@link #dynamic} has to be cleared along with the uniforms of the last frame. */
    public void clear() {
        this.distantTerrain.clear();
        this.tlas.clear();
        this.sections.clear();
        this.foliage.clear();
        this.lights.clear();
        this.entityLights.clear();
    }

    @Override
    public void close() {
        this.distantTerrain.close();
        this.sections.close();
        this.foliage.close();
        this.dynamic.close();
        this.tlas.close();
        this.lights.close();
        this.upload.close();
        this.textures.close();
    }
}
