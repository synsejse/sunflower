package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.data.Weather;
import com.synsenetwork.sunflower.client.data.Weather.Column;
import com.synsenetwork.sunflower.client.data.Weather.Kind;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector2f;

import java.util.List;

/**
 * The columns of rain and snow around the camera for {@link WeatherPass}. Vanilla works out every frame where they are,
 * what falls in them and where they meet the ground, a roof or leaves, and only its drawing of them is skipped.
 */
public final class WeatherColumns implements AutoCloseable {
    private static final Identifier RAIN = Identifier.withDefaultNamespace("textures/environment/rain.png");
    private static final Identifier SNOW = Identifier.withDefaultNamespace("textures/environment/snow.png");

    /** {@code REPEATS_PER_BLOCK} in {@code weather_pass.slang}. */
    private static final float REPEATS_PER_BLOCK = 0.25F;
    /** How much closer Complementary's wind pushes the columns per block of height. */
    private static final float TAPER = 0.08F;
    /** In which time the columns around the camera take on a new height of the ground. */
    private static final float GROUND_HALF_LIFE_SECONDS = 0.3F;
    private static final int ANIMATION_PERIOD_TICKS = 72_000;
    private static final float TICKS_PER_SECOND = 20;
    private static final int OPEN_SKY_LIGHT = 15;

    /** See {@link Weather}. Both are along x and z. */
    private record Wind(Vector2f shift, Vector2f lean, float taper) {
    }

    private final TextureTable textures;
    private final FrameBuffers buffers;
    /** 1 in the open and 0 anywhere else, where leaning columns would reach into the room. */
    private final SmoothedValue windStrength = new SmoothedValue(0.2F, 0.2F);
    private final SmoothedValue groundHeight = new SmoothedValue(GROUND_HALF_LIFE_SECONDS, GROUND_HALF_LIFE_SECONDS);
    private long lastUpdateNs;
    private boolean isFalling;

    public WeatherColumns(Gpu gpu, TextureTable textures) {
        this.textures = textures;
        this.buffers = new FrameBuffers(gpu, "weather columns", Weather.SIZE_BYTES, BufferUse.STORAGE);
    }

    public SunflowerBuffer buffer() {
        return this.buffers.get();
    }

    /** Whether there are any in the frame that was written last. */
    public boolean isFalling() {
        return this.isFalling;
    }

    /** Takes slots in the {@link TextureTable}, so it has to come before the table is bound. */
    public void write(LevelRenderState state) {
        WeatherRenderState weather = state.weatherRenderState;
        this.isFalling = !weather.rainColumns.isEmpty() || !weather.snowColumns.isEmpty();
        if (!this.isFalling) {
            return;
        }

        int rainTexture = this.textures.register(RAIN);
        int snowTexture = this.textures.register(SNOW);
        if (rainTexture == TextureTable.WHITE || snowTexture == TextureTable.WHITE) {
            this.isFalling = false;
            return;
        }

        Vec3 camera = state.cameraRenderState.pos;
        int radius = Math.min(weather.radius, Weather.MAX_RADIUS);
        Column[] columns = new Column[(2 * radius + 1) * (2 * radius + 1)];
        this.place(columns, weather.rainColumns, Kind.RAIN, camera, radius);
        this.place(columns, weather.snowColumns, Kind.SNOW, camera, radius);

        float top = (float) (Mth.floor(camera.y) + weather.radius - camera.y);
        Wind wind = this.wind(state, top, weather.radius);
        this.buffers.write(new Weather((float) Mth.frac(camera.x), (float) Mth.frac(camera.z),
                wind.shift.x, wind.shift.y, wind.lean.x, wind.lean.y, wind.taper,
                top, radius, weather.intensity, rainTexture, snowTexture, columns));
    }

    /**
     * Complementary moves the upper and lower ends of each column in the wind. What lies between them is straight, so
     * that a line through the ends of one column leans all of them. This is the one that stands on the ground below the
     * camera.
     */
    private Wind wind(LevelRenderState state, float top, int radius) {
        long now = System.nanoTime();
        float seconds = this.lastUpdateNs == 0 ? Float.POSITIVE_INFINITY : (now - this.lastUpdateNs) * 1e-9F;
        this.lastUpdateNs = now;

        ClientLevel level = Minecraft.getInstance().level;
        BlockPos position = state.cameraRenderState.blockPos;
        boolean isOpen = level.getBrightness(LightLayer.SKY, position) >= OPEN_SKY_LIGHT;
        float strength = this.windStrength.follow(isOpen ? 1 : 0, seconds);
        float ground = (float) (level.getHeight(Heightmap.Types.MOTION_BLOCKING, position.getX(), position.getZ())
                - state.cameraRenderState.pos.y);
        float bottom = this.groundHeight.follow(Math.clamp(ground, -radius, top - 1), seconds);

        float time = (state.gameTime % ANIMATION_PERIOD_TICKS + state.worldPartialTicks) / TICKS_PER_SECOND;
        float windX = Mth.sin(time * 0.3F) + 0.5F;
        float windZ = Mth.sin(time * 0.5F) * 0.5F;
        float taper = TAPER * strength;
        float topShift = strength * (0.4F * top + 0.2F) * (1 - taper * top);
        float bottomShift = strength * (0.4F * bottom + 0.2F) * (1 - taper * bottom);
        float lean = (topShift - bottomShift) / (top - bottom);
        float shift = topShift - lean * top;

        return new Wind(new Vector2f(windX, windZ).mul(shift), new Vector2f(windX, windZ).mul(lean), taper);
    }

    private void place(Column[] columns, List<ColumnInstance> falling, Kind kind, Vec3 camera, int radius) {
        int firstX = Mth.floor(camera.x) - radius;
        int firstZ = Mth.floor(camera.z) - radius;
        int width = 2 * radius + 1;
        for (ColumnInstance column : falling) {
            int x = column.x() - firstX;
            int z = column.z() - firstZ;
            if (x < 0 || x >= width || z < 0 || z >= width) {
                continue;
            }

            // Vanilla draws it upside down, from the bottom's coordinate at the top to the top's at the bottom.
            double atCamera = column.vOffset() + (column.bottomY() + column.topY() - camera.y) * REPEATS_PER_BLOCK;
            columns[z * width + x] = new Column(Mth.frac(column.uOffset()), (float) Mth.frac(atCamera),
                    (float) (column.bottomY() - camera.y), kind, LightCoordsUtil.block(column.lightCoords()));
        }
    }

    @Override
    public void close() {
        this.buffers.close();
    }
}
