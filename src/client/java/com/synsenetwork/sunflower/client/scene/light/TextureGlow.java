package com.synsenetwork.sunflower.client.scene.light;

import com.mojang.blaze3d.platform.NativeImage;
import com.synsenetwork.sunflower.client.mixin.client.renderer.texture.SpriteContentsAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Guesses the color of a block's light from its textures, where bright texels count more. Render thread only. */
final class TextureGlow {
    /** @param tint what the model multiplies the texels by, opaque */
    private record TintedSprite(SpriteContents sprite, int tint) {
    }

    /** Enough to know the color of a texture, however large those of a resource pack are. */
    private static final int MAX_SAMPLES_PER_SIDE = 32;
    /** Light looks more colorful than what gives it off, whose brightest texels are nearly white. */
    private static final double SATURATION = 1.5;
    private static final int UNTINTED = 0xFFFFFFFF;
    private static final Direction[] DIRECTIONS = Direction.values();

    /** Vanilla makes a new set on every resource reload. */
    private final BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
    private final BlockColors colors = Minecraft.getInstance().getBlockColors();

    boolean isCurrent() {
        return Minecraft.getInstance().getModelManager().getBlockStateModelSet() == this.models;
    }

    /** Linear, with a brightest channel of 1. Black if there is nothing to see. */
    Vector3f of(BlockState state) {
        Vector3f sum = new Vector3f();
        for (TintedSprite sprite : this.sprites(state)) {
            this.add(sprite, sum);
        }

        float brightest = sum.get(sum.maxComponent());
        if (brightest == 0) {
            return sum;
        }
        sum.div(brightest);
        return sum.set((float) Math.pow(sum.x, SATURATION), (float) Math.pow(sum.y, SATURATION),
                (float) Math.pow(sum.z, SATURATION));
    }

    private Set<TintedSprite> sprites(BlockState state) {
        BlockStateModel model = this.models.get(state);
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(0), parts);

        Set<TintedSprite> sprites = new HashSet<>();
        for (BlockStateModelPart part : parts) {
            this.addSprites(state, part.getQuads(null), sprites);
            for (Direction direction : DIRECTIONS) {
                this.addSprites(state, part.getQuads(direction), sprites);
            }
        }
        // Block entities and fluids have no quads.
        return sprites.isEmpty()
                ? Set.of(new TintedSprite(model.particleMaterial().sprite().contents(), UNTINTED))
                : sprites;
    }

    private void addSprites(BlockState state, List<BakedQuad> quads, Set<TintedSprite> sprites) {
        for (BakedQuad quad : quads) {
            BakedQuad.MaterialInfo material = quad.materialInfo();
            BlockTintSource tint = material.isTinted()
                    ? this.colors.getTintSource(state, material.tintIndex())
                    : null;
            int color = tint != null ? ARGB.opaque(tint.color(state)) : UNTINTED;
            sprites.add(new TintedSprite(material.sprite().contents(), color));
        }
    }

    private void add(TintedSprite tinted, Vector3f sum) {
        SpriteContents sprite = tinted.sprite();
        NativeImage image = ((SpriteContentsAccessor) sprite).sunflower$originalImage();
        int columns = Math.min(sprite.width(), MAX_SAMPLES_PER_SIDE);
        int rows = Math.min(sprite.height(), MAX_SAMPLES_PER_SIDE);
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                int texel = ARGB.multiply(tinted.tint(),
                        image.getPixel(column * sprite.width() / columns, row * sprite.height() / rows));
                Vector3f color = new Vector3f(ARGB.redFloat(texel), ARGB.greenFloat(texel), ARGB.blueFloat(texel));
                color.mul(color);
                float luma = color.dot(0.2126F, 0.7152F, 0.0722F);
                // Textures of different sizes count the same.
                sum.add(color.mul(luma * ARGB.alphaFloat(texel) / (columns * rows)));
            }
        }
    }
}
