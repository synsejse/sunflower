package com.synsenetwork.sunflower.client.render;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * The columns of rain and snow around the camera for {@code weather.slang}. Vanilla works out every frame where they
 * are, what falls in them and where they meet the ground, a roof or leaves, and only its drawing of them is skipped.
 */
final class WeatherColumns implements AutoCloseable {
    private static final Identifier RAIN = Identifier.withDefaultNamespace("textures/environment/rain.png");
    private static final Identifier SNOW = Identifier.withDefaultNamespace("textures/environment/snow.png");

    // Mirrored in weather.slang, like the layout of the buffer.
    private static final int MAX_RADIUS = 10;
    private static final int KIND_RAIN = 1;
    private static final int KIND_SNOW = 2;
    private static final float REPEATS_PER_BLOCK = 0.25F;

    private static final int OFFSET_RADIUS = 32;
    private static final int OFFSET_COLUMNS = 48;
    private static final int COLUMN_BYTES = 16;
    private static final int SIZE_BYTES = OFFSET_COLUMNS + (2 * MAX_RADIUS + 1) * (2 * MAX_RADIUS + 1) * COLUMN_BYTES;

    /** How much closer Complementary's wind pushes the columns per block of height. */
    private static final float TAPER = 0.08F;
    /** In which time the columns around the camera take on a new height of the ground. */
    private static final float GROUND_HALF_LIFE_SECONDS = 0.3F;
    private static final int ANIMATION_PERIOD_TICKS = 72_000;
    private static final float TICKS_PER_SECOND = 20;
    private static final int OPEN_SKY_LIGHT = 15;

    private final TextureTable textures;
    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    /** 1 in the open and 0 anywhere else, where leaning columns would reach into the room. */
    private final Smoothed wind = new Smoothed(0.2F, 0.2F);
    private final Smoothed groundHeight = new Smoothed(GROUND_HALF_LIFE_SECONDS, GROUND_HALF_LIFE_SECONDS);
    private long lastUpdateNs;
    private boolean closed;

    WeatherColumns(VkContext ctx, TextureTable textures) {
        this.textures = textures;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = VkBufferAlloc.hostVisible(
                    ctx, "weather columns", SIZE_BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
    }

    VkBufferAlloc buffer(int frame) {
        return this.buffers[frame];
    }

    /** Takes slots in the {@link TextureTable}, so it has to come before the table is bound. */
    void write(int frame, LevelRenderState state) {
        ByteBuffer out = this.buffers[frame].mapped();
        WeatherRenderState weather = state.weatherRenderState;
        boolean hasColumns = !weather.rainColumns.isEmpty() || !weather.snowColumns.isEmpty();
        out.putInt(OFFSET_RADIUS, 0);
        if (!SunflowerConfig.HANDLER.instance().weatherEffects || !hasColumns) {
            return;
        }

        int rainTexture = this.register(RAIN);
        int snowTexture = this.register(SNOW);
        if (rainTexture == TextureTable.WHITE || snowTexture == TextureTable.WHITE) {
            return;
        }

        Vec3 camera = state.cameraRenderState.pos;
        int radius = Math.min(weather.radius, MAX_RADIUS);
        float top = (float) (Mth.floor(camera.y) + weather.radius - camera.y);
        out.putFloat(0, (float) Mth.frac(camera.x))
                .putFloat(4, (float) Mth.frac(camera.z));
        this.writeWind(out, state, top, weather.radius);
        out.putFloat(28, top)
                .putInt(OFFSET_RADIUS, radius)
                .putFloat(36, weather.intensity)
                .putInt(40, rainTexture)
                .putInt(44, snowTexture);

        int width = 2 * radius + 1;
        MemoryUtil.memSet(MemoryUtil.memSlice(out, OFFSET_COLUMNS, width * width * COLUMN_BYTES), 0);
        this.writeColumns(out, weather.rainColumns, KIND_RAIN, camera, radius);
        this.writeColumns(out, weather.snowColumns, KIND_SNOW, camera, radius);
    }

    private int register(Identifier id) {
        var texture = Minecraft.getInstance().getTextureManager().getTexture(id);
        return this.textures.register(((VulkanGpuTextureView) texture.getTextureView()).vkImageView(),
                ((VulkanGpuSampler) texture.getSampler()).vkSampler());
    }

    /**
     * Complementary moves the upper and lower ends of each column in the wind. What lies between them is straight, so
     * that a line through the ends of one column leans all of them. This is the one that stands on the ground below the
     * camera.
     */
    private void writeWind(ByteBuffer out, LevelRenderState state, float top, int radius) {
        long now = System.nanoTime();
        float seconds = (now - this.lastUpdateNs) * 1e-9F;
        this.lastUpdateNs = now;

        var level = Minecraft.getInstance().level;
        var position = state.cameraRenderState.blockPos;
        boolean isOpen = level.getBrightness(LightLayer.SKY, position) >= OPEN_SKY_LIGHT;
        float wind = this.wind.follow(isOpen ? 1 : 0, seconds);
        float ground = (float) (level.getHeight(Heightmap.Types.MOTION_BLOCKING, position.getX(), position.getZ())
                - state.cameraRenderState.pos.y);
        float bottom = this.groundHeight.follow(Math.clamp(ground, -radius, top - 1), seconds);

        float time = (state.gameTime % ANIMATION_PERIOD_TICKS + state.worldPartialTicks) / TICKS_PER_SECOND;
        float windX = Mth.sin(time * 0.3F) + 0.5F;
        float windZ = Mth.sin(time * 0.5F) * 0.5F;
        float taper = TAPER * wind;
        float topShift = wind * (0.4F * top + 0.2F) * (1 - taper * top);
        float bottomShift = wind * (0.4F * bottom + 0.2F) * (1 - taper * bottom);
        float lean = (topShift - bottomShift) / (top - bottom);
        float shift = topShift - lean * top;

        out.putFloat(8, shift * windX)
                .putFloat(12, shift * windZ)
                .putFloat(16, lean * windX)
                .putFloat(20, lean * windZ)
                .putFloat(24, taper);
    }

    private void writeColumns(ByteBuffer out, List<ColumnInstance> columns, int kind, Vec3 camera, int radius) {
        int firstX = Mth.floor(camera.x) - radius;
        int firstZ = Mth.floor(camera.z) - radius;
        int width = 2 * radius + 1;
        for (ColumnInstance column : columns) {
            int x = column.x() - firstX;
            int z = column.z() - firstZ;
            if (x < 0 || x >= width || z < 0 || z >= width) {
                continue;
            }

            // Vanilla draws the picture upside down, from the bottom's coordinate at the top to the top's at the bottom.
            double atCamera = column.vOffset() + (column.bottomY() + column.topY() - camera.y) * REPEATS_PER_BLOCK;
            int offset = OFFSET_COLUMNS + (z * width + x) * COLUMN_BYTES;
            out.putFloat(offset, Mth.frac(column.uOffset()))
                    .putFloat(offset + 4, (float) Mth.frac(atCamera))
                    .putFloat(offset + 8, (float) (column.bottomY() - camera.y))
                    .putInt(offset + 12, kind | LightCoordsUtil.block(column.lightCoords()) << 8);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        for (VkBufferAlloc buffer : this.buffers) {
            buffer.close();
        }
    }
}
