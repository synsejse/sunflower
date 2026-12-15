// The materials in ipbr.slang of everything but opaque blocks.
implementing ipbr;

extension IpbrMaterial
{
    // Entities have an image of their own, which atlases for particles and items are much larger than.
    bool isEntityTexture()
    {
        uint width, height;
        textures[NonUniformResourceIndex(textureIndex)].GetDimensions(width, height);
        return width < 900;
    }

    [mutating] void lightUpIf(bool isGlowing, float strength)
    {
        if (isGlowing)
            emission = strength;
    }

    // Water, ice and glass have nothing to show without reflections of their own.
    [mutating] void evaluateTranslucentBlock()
    {
        // Nether Portal.
        if (id == 30020)
        {
            emission = clamp(pow8(color.r) * 120, 0.03, 1.2) * 8;
            color *= color * float3(1.25, 1, 0.65);
        }
        // Beacon.
        else if (id == 32016)
            beacon();
    }

    [mutating] void beacon()
    {
        if (color.b <= 0.5)
        {
            highlightSmoothness = atMost1(color.r * 1.5);
            highlightStrength = 2 + atMost1(color.r * 3) * 1.5;
            return;
        }

        bool isGlass = color.g - color.b < 0.01 && color.g < 0.99;
        if (isGlass)
            return;

        float brightness = length(color);
        float lift = brightness > 1.65 ? 0.2
            : brightness > 1.5 ? 0.15
            : brightness > 1.3 ? 0.08
            : brightness > 1.15 ? 0.035
            : 0;
        color = float3(0.1, 1, 0.92) + lift;
        emission = 3.5;
    }

    [mutating] void evaluateBlockEntity()
    {
        switch (id)
        {
        // Sign: its text is tinted.
        case 5004:
            grain = 0.66;
            if (tint.r + tint.g + tint.b > 2.99 && blockLight <= 0.999)
                break;

            highlightStrength = 0;
            // The text of glow ink is always at full light.
            if (blockLight > 0.99)
            {
                emission = 1;
                color *= length(color) + 0.5;
            }
            else
                color *= 5;
            break;
        // Chest.
        case 5008:
            highlightSmoothness = pow2(color.g);
            grain = 0.66;
            break;
        // Ender Chest.
        case 5012:
        {
            float factor = min(pow2(color.g), 0.25);
            highlightSmoothness = factor * 2;
            if (color.g > color.r || color.b > color.g)
                emission = pow2(factor) * 20;
            emission += 0.35;
            grain = 0.66;
            break;
        }
        // Shulker Box, Head, Bed, Banner.
        case 5016:
        case 5036:
            grain = 0.2;
            break;
        // Conduit: its wind and the eye.
        case 5020:
            if (color.b > color.r)
                emission = color.r * 16;
            else if (color.r > color.b * 2.5)
            {
                emission = 20;
                color *= float3(1, 0.25, 0.1);
            }
            break;
        // Bell.
        case 5028:
            if (color.r + color.g > color.b + 0.5)
                goldBlock();
            else
                stone();
            break;
        // Copper Chest, Copper Golem Statue.
        case 5032:
            copperBlock();
            break;
        // The enchanting table's book. Complementary Shaders gives it the ID of the table's block.
        case 5052:
            highlightSmoothness = pow2(color.g) * 0.35;
            lightUpIf(color.b < 0.0001 && color.r > color.g, color.g * 3.5);
            break;
        }
    }

    [mutating] void evaluateEntity()
    {
        switch (id & ~3u)
        {
        // End Crystal.
        case 50000:
            if (color.g * 1.2 < color.r)
            {
                emission = 12 * color.g;
                color.r *= 1.1;
            }
            break;
        // Lightning Bolt.
        case 50004:
            color = float3(1, 1.1, 1.4);
            emission = 0.5;
            break;
        // Iron Golem, with red eyes.
        case 50012:
            if (isColor(color, 141, 0, 42))
            {
                color = float3(1, 0.3, 0.4);
                emission = 1;
            }
            else if (isColor(color, 30, 0, 14))
            {
                color = float3(0.2, 0, 0);
                emission = 0.35;
            }
            else
                ironBlock();
            smoothness *= 0.4;
            break;
        // Player.
        case 50016:
            grain = 0.5;
            break;
        // Blaze.
        case 50020:
            emission = min(color.r, 0.7) * 1.4;
            lightUpIf(abs(dot(color, color) - 1.5) > 1.4, 5);
            break;
        // Creeper.
        case 50024:
            emission = positive(color.b - color.g - color.r) * 10;
            break;
        // Drowned and their young.
        case 50028:
            lightUpIf(isColor(color, 143, 241, 215) || isColor(color, 49, 173, 183) || isColor(color, 101, 224, 221)
                || isColor(color, 164, 255, 247) || isColor(color, 116, 255, 254) || isColor(color, 56, 199, 210),
                2.5);
            break;
        // Guardian.
        case 50032:
            if (maxDifference(color) < 0.1 && color.b > 0.5 && color.b < 0.88)
            {
                emission = pow2(fastPow1_5(color.b)) * 5;
                color *= color;
            }
            break;
        // Elder Guardian.
        case 50036:
            if (isColor(color, 203, 177, 165) || isColor(color, 214, 155, 126))
            {
                emission = pow2(fastPow1_5(color.b)) * 10;
                color.r *= 1.2;
            }
            break;
        // Endermite.
        case 50040:
            if (isColor(color, 87, 23, 50))
            {
                emission = 8;
                color *= color;
            }
            break;
        // Ghast.
        case 50044:
            emission = positive(color.r - color.g - color.b) * 6;
            break;
        // Glow Squid.
        case 50048:
            emission = pow4(min(dot(color, color) * 0.65, 1.5)) + 0.45;
            break;
        // Magma Cube.
        case 50052:
            emission = color.g * 6;
            break;
        // Stray.
        case 50056:
            lightUpIf(isColor(color, 230, 242, 246) && uv.y > 0.35, 1.75);
            break;
        // Vex.
        case 50060:
            emission = pow4(color.r) * 3.5 + 0.5;
            break;
        // Witch.
        case 50064:
            lightUpIf(color.g * 1.5 > color.b + color.r, 2 * color.g);
            break;
        // Wither, Wither Skull.
        case 50068:
            lightUpIf(dot(color, color) > 1, 3);
            break;
        // Experience Orb.
        case 50072:
            emission = 7.5;
            color *= color;
            break;
        // Allay.
        case 50080:
            if (isEntityTexture())
                emission = color.r > 0.9 && color.b > 0.9 ? 5 + color.g : color.g;
            break;
        // The fire on entities.
        case 50088:
            emission = 1.3;
            break;
        // Trident.
        case 50092:
            polish(color.g);
            break;
        // Minecarts.
        case 50096:
            if (isEntityTexture() && color.r * color.g * color.b + color.b > 0.3)
            {
                ironBlock();
                smoothness *= 0.6;
            }
            break;
        // Bogged.
        case 50100:
            lightUpIf(isColor(color, 239, 254, 194), 2.5);
            break;
        // Piglin, Hoglin: the white of their eyes is the one next to their skin.
        case 50104:
            if (isEntityTexture() && (isColor(color, 255, 255, 255) || isColor(color, 255, 242, 246)))
            {
                float3 next = texel(int2(1, 0));
                lightUpIf(isColor(next, 201, 130, 101) || isColor(next, 241, 158, 152) || isColor(next, 223, 127, 119)
                    || isColor(next, 165, 99, 80) || isColor(next, 213, 149, 122) || isColor(next, 255, 255, 255), 1);
            }
            break;
        // Creaking.
        case 50108:
            if (color.r > 0.7 && color.r > color.g * 1.2 && color.g > color.b * 2)
            {
                emission = 5 * color.g;
                color *= color;
            }
            break;
        // Copper Golem.
        case 50116:
            copperBlock();
            smoothness *= 0.5;
            break;
        // Parched: likewise its eyes.
        case 50120:
            if (isColor(color, 254, 235, 194))
            {
                float3 below = texel(int2(0, 1));
                lightUpIf(isColor(below, 135, 126, 118) || isColor(below, 106, 103, 98), 1.75);
            }
            break;
        // Zombie Nautilus.
        case 50124:
            lightUpIf(isColor(color, 143, 241, 215) || isColor(color, 101, 224, 221), 1.5);
            break;
        // Dragon Fireball.
        case 50148:
        {
            float glow = min(0.75, positive(color.r + color.b - color.g));
            color.g *= 1 - glow;
            emission = glow * 5;
            break;
        }
        }
    }

    [mutating] void evaluateItem()
    {
        if (id >= 45000)
            evaluateTool();
        else
            evaluateGlowingItem();
    }

    [mutating] void evaluateGlowingItem()
    {
        switch (id)
        {
        // Lava Bucket.
        case 44013:
            if (color.r + color.g > color.b * 2)
            {
                emission = (color.r + color.g - color.b * 1.5) * 1.8;
                color.rg += color.b * float2(0.4, 0.15);
                color.b *= 0.8;
            }
            else
                ironBlock();
            break;
        // Spectral Arrow.
        case 44040:
            emission = 1;
            break;
        // End Crystal.
        case 44053:
            if (color.g < color.r)
            {
                emission = 3;
                color.r *= 1.1;
            }
            break;
        // Trident.
        case 44085:
            polish(color.g);
            break;
        // Bottle o' Enchanting, Glow Ink Sac.
        case 44086:
        case 44092:
            emission = color.b * 2;
            break;
        // Eye of Ender.
        case 44090:
            polish(1);
            highlightStrength = 2;
            emission = positive(color.g - color.b * 0.25);
            color = pow(color, 1 - 0.75 * emission);
            break;
        // Blaze Rod, Blaze Powder.
        case 44093:
            emission = color.g;
            color = easeOut2(color);
            break;
        // Glowstone Dust.
        case 44094:
            emission = dot(color, color) * 0.5 + 1;
            break;
        // Prismarine Crystals.
        case 44095:
            emission = fastPow1_5(color.r) * 2.5 + 0.2;
            break;
        // Nether Star.
        case 44096:
            emission = pow2(color.r + color.g) * 0.5;
            break;
        }
    }

    [mutating] void evaluateTool()
    {
        switch (id & ~3u)
        {
        // Armor Trims.
        case 45000:
            polish(0.5);
            highlightStrength = 2;
            break;
        // Wooden Tools, Bow, Fishing Rod.
        case 45004:
            sprucePlanks();
            polish(min(highlightSmoothness, 0.4));
            break;
        // Stone Tools.
        case 45008:
            if (isStick(color))
                sprucePlanks();
            else
                stone();
            break;
        // Iron Tools, Iron and Chainmail Armor, Iron Ingot, Flint and Steel, Shears, Spyglass.
        case 45012:
            if (isStick(color))
                sprucePlanks();
            else
                ironBlock();
            break;
        // Golden Tools, Golden Armor, Gold Ingot, Golden Food.
        case 45016:
            if (isStick(color))
                sprucePlanks();
            else
                goldBlock();
            break;
        // Diamond Tools, Diamond Armor, Diamond, Emerald.
        case 45020:
            if (isStick(color))
                sprucePlanks();
            else
                diamondBlock();
            break;
        // Netherite Tools, Netherite Armor, Netherite Ingot.
        case 45024:
            fresnel = FRESNEL_INTENSE;
            highlightSmoothness = atMost1(color.b * 1.65);
            highlightStrength = highlightSmoothness * 2;
            smoothness = pow2(highlightSmoothness) * 0.5;
            grain = 0.33;
            break;
        // Buckets.
        case 45036:
            if (maxDifference(color) < 0.01)
                ironBlock();
            else
            {
                polish(color.b);
                highlightStrength = color.b * 2;
            }
            break;
        // Fire Charge.
        case 45048:
            emission = positive(color.r + color.g - color.b * 0.5);
            break;
        // Chorus Fruit.
        case 45052:
            emission = positive(color.b * 2 - color.r) * 1.5;
            break;
        // Amethyst Shard.
        case 45056:
            amethyst();
            break;
        // Shield.
        case 45060:
            polish(min(color.r * color.g * color.b * 4, 0.7) * 0.7);
            highlightStrength = smoothness * 3;
            break;
        // Turtle Shell.
        case 45064:
            polish(color.g * 0.7);
            highlightStrength = smoothness * 3;
            break;
        // Ender Pearl.
        case 45068:
            polish(1);
            highlightStrength = 2;
            break;
        // Clock: the sky on its dial glows.
        case 45076:
            if (isColor(color, 255, 255, 0) || isColor(color, 204, 204, 0) || isColor(color, 73, 104, 216)
                || isColor(color, 58, 83, 172) || isColor(color, 108, 108, 137) || isColor(color, 86, 86, 109))
            {
                emission = 1;
                color += 0.1;
            }
            goldBlock();
            break;
        // Compass.
        case 45080:
            lightUpIf(color.r - 0.1 > color.b + color.g, color.r * 1.5);
            ironBlock();
            break;
        // Echo Shard, Recovery Compass, Music Disc 5.
        case 45084:
            emission = positive(color.b + color.g - color.r * 2);
            ironBlock();
            break;
        // Totem of Undying.
        case 45108:
            goldBlock();
            break;
        // Trial Key, Ominous Trial Key.
        case 45112:
            emission = abs(color.r - color.b) * 3;
            color = pow(color, 1 + 0.5 * sqrt(emission));
            break;
        // Copper Tools, Copper Armor, Copper Ingot.
        case 45116:
            copperBlock();
            smoothness *= 0.5;
            break;
        // The goggles of a Ghast Harness.
        case 45120:
            if (isColor(color, 139, 193, 205) || isColor(color, 208, 234, 233) || isColor(color, 109, 152, 161)
                || isColor(color, 168, 208, 217)
                || (isColor(color, 255, 255, 255) && isColor(texel(int2(0, 1)), 109, 152, 161)))
            {
                polish(1);
                highlightStrength = 2 - dot(color, float3(0.25));
            }
            break;
        }
    }
};
