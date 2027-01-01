package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import org.jspecify.annotations.Nullable;

/**
 * {@code Weather} in {@code weather_pass.slang}.
 *
 * @param cameraX     where the camera is within its block
 * @param shiftX      wind moves a point of a column by shift + lean * height
 * @param taper       how much closer it pushes that per block of height
 * @param top         where all columns begin, relative to the camera
 * @param radius      how many columns there are on each side of the camera's, at most {@link #MAX_RADIUS}
 * @param rainTexture in the {@code TextureTable}
 * @param columns     row by row to the south, {@code null} where nothing falls
 */
public record Weather(float cameraX, float cameraZ, float shiftX, float shiftZ, float leanX, float leanZ,
                      float taper, float top, int radius, float intensity, int rainTexture, int snowTexture,
                      @Nullable Column[] columns) implements ShaderStruct {
    public static final int MAX_RADIUS = 10;
    private static final int MAX_COLUMNS = (2 * MAX_RADIUS + 1) * (2 * MAX_RADIUS + 1);
    public static final int SIZE_BYTES = 48 + MAX_COLUMNS * 16;

    /** What falls in a column. The ordinals are those of {@code KIND_*}. */
    public enum Kind {
        NONE, RAIN, SNOW
    }

    /**
     * @param u          what to add to the picture's coordinates at the height of the camera
     * @param bottom     relative to the camera
     * @param blockLight from 0 to 15
     */
    public record Column(float u, float v, float bottom, Kind kind, int blockLight) implements ShaderStruct {
        private static final Column EMPTY = new Column(0, 0, 0, Kind.NONE, 0);
        private static final int LIGHT_SHIFT = 8;

        @Override
        public void write(Std140Writer out) {
            out.put(this.u, this.v)
                    .put(this.bottom)
                    .put(this.kind.ordinal() | this.blockLight << LIGHT_SHIFT);
        }
    }

    @Override
    public void write(Std140Writer out) {
        out.put(this.cameraX, this.cameraZ)
                .put(this.shiftX, this.shiftZ)
                .put(this.leanX, this.leanZ)
                .put(this.taper)
                .put(this.top)
                .put(this.radius)
                .put(this.intensity)
                .put(this.rainTexture)
                .put(this.snowTexture);
        for (int i = 0; i < MAX_COLUMNS; i++) {
            Column column = i < this.columns.length ? this.columns[i] : null;
            (column != null ? column : Column.EMPTY).write(out);
        }
    }
}
