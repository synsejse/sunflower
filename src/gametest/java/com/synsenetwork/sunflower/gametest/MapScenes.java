package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

import java.awt.Color;
import java.awt.image.BufferedImage;

/** A wall of framed maps, each of which has a texture of its own. */
final class MapScenes extends SceneGroup {
    private static final int WALL_X = 1850;
    private static final int WALL_Y = -60;
    private static final int WALL_Z = 20;
    private static final int COLUMNS = 40;
    private static final int ROWS = 22;
    private static final int MAX_LOADING_TICKS = 200;
    /** Of colors, from 0 to 1. The maps are red, and what gets no texture is white. */
    private static final float MIN_SATURATION = 0.3F;
    private static final double MAX_WHITE_SHARE = 0.001;

    MapScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void mapWall() {
        this.run("gamemode spectator @a");
        this.visit((WALL_X + COLUMNS / 2) + " " + (WALL_Y + ROWS / 2) + " " + (WALL_Z - 6) + " 0 0");
        this.run("fill %d %d %d %d %d %d stone".formatted(WALL_X, WALL_Y, WALL_Z,
                WALL_X + COLUMNS - 1, WALL_Y + ROWS - 1, WALL_Z));
        MapId last = this.world.getServer().computeOnServer(this::hangMaps);
        this.context.waitFor(client -> client.level.getMapData(last) != null, MAX_LOADING_TICKS);

        this.toggleHud();
        // All of the wall is around the camera, whose view it fills.
        this.goTo(NOON, (WALL_X + COLUMNS / 2) + " " + (WALL_Y + ROWS / 2 - 1) + " " + (WALL_Z - 6) + " 0 0");
        BufferedImage picture = this.picture("map_wall");
        this.toggleHud();

        int white = 0;
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                Color color = new Color(picture.getRGB(x, y));
                float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null);
                white += hsb[1] < MIN_SATURATION ? 1 : 0;
            }
        }
        double share = (double) white / (picture.getWidth() * picture.getHeight());
        if (share > MAX_WHITE_SHARE) {
            throw new AssertionError("Maps without their texture cover " + share + " of the picture");
        }
    }

    /** Covers the wall, and returns the last map to look for on the client. */
    private MapId hangMaps(MinecraftServer server) {
        ServerLevel level = server.overworld();
        byte red = MapColor.COLOR_RED.getPackedId(MapColor.Brightness.NORMAL);
        ItemStack map = ItemStack.EMPTY;
        for (int i = 0; i < COLUMNS * ROWS; i++) {
            map = MapItem.create(level, 0, 0, (byte) 0, false, false);
            MapItemSavedData data = MapItem.getSavedData(map, level);
            for (int texel = 0; texel < MapItem.IMAGE_WIDTH * MapItem.IMAGE_HEIGHT; texel++) {
                data.setColor(texel % MapItem.IMAGE_WIDTH, texel / MapItem.IMAGE_WIDTH, red);
            }

            BlockPos position = new BlockPos(WALL_X + i % COLUMNS, WALL_Y + i / COLUMNS, WALL_Z - 1);
            ItemFrame frame = new ItemFrame(level, position, Direction.NORTH);
            frame.setItem(map);
            level.addFreshEntity(frame);
        }
        return map.get(DataComponents.MAP_ID);
    }
}
