// Crafted blocks, sources of light and sculk in ipbr.slang.
implementing ipbr;

extension IpbrMaterial
{
    [mutating] void anvil()
    {
        smoothness = color.r;
    }

    bool isCauldronContent()
    {
        float2 fromAxis = abs(placeInBlock.xz - 0.5);
        return !isMoving && normal.y > 0.9 && placeInBlock.y > 0.3 && max(fromAxis.x, fromAxis.y) < 0.375;
    }

    [mutating] void redstoneTorch()
    {
        // More would turn the pure red around the head white where the eyes are used to the dark.
        static const float MAX_EMISSION = 2;

        if (color.r > 0.65 && abs(color.g - color.b) < 0.1)
        {
            emission = min(3.4 - 2.2 * color.g, MAX_EMISSION);
            color *= color;
            color.gb = max(color.gb * float2(0.75, 0.5), color.gb * color.gb);
        }
        else if (color.r > color.g * 2)
            redstoneBlock();
    }

    [mutating] void evaluateCrafted()
    {
        switch (id)
        {
        case SurfaceMaterial::Prismarine:
            smoothness = pow2(color.g) * 0.8;
            break;
        case SurfaceMaterial::DarkPrismarine:
            smoothness = pow2(color.g) * 2;
            break;
        case SurfaceMaterial::Terracotta:
            smoothness = 0.25;
            break;
        case SurfaceMaterial::GlazedTerracotta:
            smoothness = 0.75;
            break;
        case SurfaceMaterial::Concrete:
            smoothness = 0.4;
            break;
        case SurfaceMaterial::ConcretePowder:
            smoothness = 0.2;
            break;
        case SurfaceMaterial::BoneBlock:
            smoothness = color.r * 0.2;
            break;
        case SurfaceMaterial::Anvil:
            anvil();
            break;
        case SurfaceMaterial::WaterCauldron:
            if (isCauldronContent())
            {
                reflectance = WATER_REFLECTANCE;
                smoothness = 1;
            }
            else
                anvil();
            break;
        case SurfaceMaterial::PowderSnowCauldron:
            if (isCauldronContent())
                snow();
            else
                anvil();
            break;
        case SurfaceMaterial::LavaCauldron:
            if (isCauldronContent())
                lava();
            else
                anvil();
            break;
        case SurfaceMaterial::Rail:
        {
            float3 shade = texel();
            if (shade.r > 0.1 && shade.g + shade.b < 0.1)
            {
                if (shade.r > 0.5)
                {
                    // Averaged with the gold around it, the glow would turn orange in the distance.
                    color = shade * shade;
                    emission = 8 * color.r;
                }
                else if (shade.r > shade.g * 2)
                    redstoneBlock();
            }
            else if (abs(shade.r - shade.b) < 0.15)
                ironBlock();
            else if (shade.g > shade.b * 2)
                goldBlock();
            else
                oakPlanks();
            break;
        }
        case SurfaceMaterial::Lever:
            if (color.r * 0.5 > color.g + color.b)
            {
                color *= color;
                emission = 4;
            }
            else
                cobblestone();
            break;
        case SurfaceMaterial::Repeater:
        {
            float3 shade = texel() * tint;
            if (maxDifference(shade) > 0.125 || shade.b > 0.99)
            {
                color = shade;
                if (color.r < 0.999 && color.b > 0.4)
                    color.gb *= 0.5;
                redstoneTorch();
            }
            else
                smoothness = pow2(color.g) * 0.6;
            break;
        }
        case SurfaceMaterial::Observer:
            if (color.r > 0.1 && color.g + color.b < 0.1)
                redstoneTorch();
            else
                cobblestone();
            break;
        case SurfaceMaterial::Crafter:
            smoothness = max(pow2(color.b), 0.2);
            if (color.r > 2.5 * (color.g + color.b))
            {
                emission = 4;
                color *= color;
            }
            break;
        case SurfaceMaterial::Target:
            smoothness = pow2(color.r) * 0.5;
            break;
        case SurfaceMaterial::HitTarget:
            smoothness = pow2(color.r) * 0.5;
            if (color.r > color.g + color.b)
            {
                bool isOuterRing = isColor(color, 220, 74, 74);
                emission = isOuterRing ? 5 : 3;
                color *= lerp(1, pow2(color), isOuterRing ? 0.9 : 1);
            }
            break;
        case SurfaceMaterial::BrewingStand:
        {
            float3 fromCenter = abs(placeInBlock - 0.5);
            bool isRod = color.r + color.g > color.b * 3 && max(fromCenter.x, fromCenter.z) < 0.07;
            if (isRod)
                emission = 2.5 * fastPow1_5(pow2(1 - dot(fromCenter, fromCenter) * 1.3333333));
            else
                cobblestone();
            break;
        }
        case SurfaceMaterial::EnchantingTable:
            if (dot(color, color) < 0.19 && color.r < color.b)
                obsidian();
            else if (color.g >= color.r)
                diamondBlock();
            else
                smoothness = color.r * 0.3 + 0.1;
            break;
        case SurfaceMaterial::CommandBlock:
        {
            float3 shade = texel();
            bool isButton = maxDifference(shade) > 0.1 && fromMiddleToEdge() < 0.375
                && !isColor(shade, 111, 73, 43) && !isColor(shade, 207, 166, 139) && !isColor(shade, 155, 139, 207)
                && !isColor(shade, 161, 195, 180) && !isColor(shade, 201, 143, 107) && !isColor(shade, 135, 121, 181)
                && !isColor(shade, 131, 181, 145);
            if (isButton)
            {
                emission = 6;
                color = shade * shade;
                addedGlow = 0.5;
            }
            else
                smoothness = dot(color, color) * 0.33;
            break;
        }
        case SurfaceMaterial::StructureBlock:
            emission = 2.5 * pow2(positive(1 - 1.125 * pow2(fromMiddleSquared()))) + 1;
            color = lerp(color, pow2(color), 0.5);
            break;
        case SurfaceMaterial::Spawner:
            smoothness = color.b + 0.2;
            emission = 2 * float(isColor(color, 110, 4, 83));
            break;
        case SurfaceMaterial::TrialSpawner:
            smoothness = positive(color.b - color.r * 0.5);
            break;
        case SurfaceMaterial::ActiveTrialSpawner:
            smoothness = positive(color.b - color.r * 0.5);
            emission = positive(color.r - color.b) * 3;
            color = pow(color, 1 + 0.5 * sqrt(emission));
            break;
        case SurfaceMaterial::OminousTrialSpawner:
        {
            float brightest = max3(color.r, color.g, color.b);
            float darkest = min(min(color.r, color.g), color.b);
            float range = min(brightest + darkest, 2 - (brightest + darkest));
            float saturation = range > 0 ? (brightest - darkest) / range : 0;
            smoothness = positive(color.b - pow2(saturation) * 0.5) * 0.5 + 0.1;
            emission = saturation > 0.5 ? 4 : 0;
            color = pow(color, 1 + (0.3 + 0.5 * color.r) * emission);
            break;
        }
        }
    }

    // From 0 where lava has cooled to a crust, to 1. How many blocks the noise spans has to divide the 64,000 after
    // which positions repeat.
    float lavaHeat()
    {
        static const float LARGE_BLOCKS = 200;
        static const float SMALL_BLOCKS = 64;
        static const float2 COOL_TO_HOT = float2(0.36, 0.62);

        float2 place = (floor((worldPosition.xz + worldPosition.y) * 16) + 0.5) / 16;
        float drift = frame.repetitions(1);
        float bend = 0.12 * sampleNoise(place / 160).g;
        float large = sampleNoise(place / LARGE_BLOCKS + bend + float2(1, 0) * drift).g;
        float small = sampleNoise(place / SMALL_BLOCKS - bend + float2(-2, 3) * drift).g;
        return smoothstep(COOL_TO_HOT.x, COOL_TO_HOT.y, lerp(large, small, 0.35));
    }

    [mutating] void lava()
    {
        color *= 0.84;
        emission = luma(color) * 7.48 + 0.5;
        if (frame.lavaCrust != 0)
        {
            float cooled = 1 - lavaHeat();
            emission *= 1.08 - 0.5 * cooled;
            // Red is the last to go.
            color = pow(color, 1 + 0.6 * cooled);
        }
        addedGlow = clamp(pow8(smooth(emission * 0.28)), 0.12, 0.4) * 1.3 * float3(0.25, 0.175, 0.175);
        drainage = 1;
    }

    [mutating] void lanternMetal()
    {
        smoothness = color.b;
    }

    // Of a smoker or a blast furnace.
    bool isFurnaceFire()
    {
        return color.r > color.b * 2 && dot(color, color) > 0.7;
    }

    [mutating] void campfireFlame(float strength)
    {
        emission = strength;
        color *= easeOut2(luma(color));
    }

    // Sea lanterns and end rods look dimmer from far away.
    float fadingWithDistance()
    {
        return 0.4 + positive(0.6 - 0.006 * distance);
    }

    [mutating] void beacon()
    {
        if (color.b <= 0.5)
        {
            smoothness = color.r * 1.5;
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

    [mutating] void froglight(float power)
    {
        emission = (0.6 + pow(dot(color, color) * 0.33, power)) * 1.7;
        color = pow2(color);
    }

    // Returns whether it is the dark flesh, which may glow, and not a bone in it.
    [mutating] bool sculk()
    {
        float bone = positive(color.r * 1.25 - color.b);
        smoothness = bone * 1.7;
        return bone < 0.0001;
    }

    float sculkGlow()
    {
        return pow2(positive(color.g - color.r));
    }

    // Returns whether it is the amethyst on a calibrated sculk sensor.
    [mutating] bool calibratedAmethyst()
    {
        float3 shade = texel();
        if (shade.r + shade.b <= shade.g * 2.2 && shade.r <= 0.99)
            return false;

        // The quad ends where the crystal does, about half way to the edge of the texture.
        emission = pow2((1 - fromMiddleToEdge() / 2) * color.g) * 5.4 + 1.2 * color.g;
        color.g *= 1 - emission * 0.07;
        color *= color.g;
        return true;
    }

    [mutating] void evaluateLight()
    {
        switch (id)
        {
        case SurfaceMaterial::Lava:
            lava();
            break;
        case SurfaceMaterial::Fire:
            emission = 2.35;
            color *= easeOut2(luma(color));
            break;
        case SurfaceMaterial::SoulFire:
            emission = 2.1;
            color = fastPow1_5(color);
            break;
        case SurfaceMaterial::Torch:
            if (color.r > 0.95)
            {
                emission = luma(color) * 3.5;
                // The tone curve lets green catch up with red in light this bright, which turned orange lemon yellow.
                color.g *= color.g;
                color.r *= 1.3;
                color.b *= 0.5;
            }
            break;
        case SurfaceMaterial::SoulTorch:
            if (color.b > 0.6)
            {
                emission = 2.7;
                color = fastPow1_5(color);
                color.r = atMost1(color.r + 0.1);
            }
            break;
        case SurfaceMaterial::CopperTorch:
            if (color.g - color.r > 0.22 || luma(color) > 0.99)
                emission = 2.95;
            break;
        case SurfaceMaterial::RedstoneTorch:
            redstoneTorch();
            break;
        case SurfaceMaterial::RedstoneWire:
            redstoneBlock();
            emission = pow2((color.r / tint.r + color.r) * 0.5) * 3.5;
            color.gb *= 0.25;
            break;
        case SurfaceMaterial::RedstoneLamp:
        case SurfaceMaterial::LitRedstoneLamp:
        {
            bool isLit = id == SurfaceMaterial::LitRedstoneLamp;
            smoothness = color.r * (isLit ? 0.35 : 0.5) + 0.2;
            if (isLit && color.b > 0.1)
            {
                emission = pow2(dot(color, color));
                color = fastPow1_5(color);
                addedGlow = emission * 0.2;
            }
            break;
        }
        case SurfaceMaterial::Lantern:
            lanternMetal();
            emission = 4.3 * positive(color.r - color.b) + min(pow4(0.75 * dot(color, color)), 5);
            color.gb *= pow(float2(0.8, 0.7), sqrt(emission) * 0.5);
            break;
        case SurfaceMaterial::SoulLantern:
            lanternMetal();
            emission = 1.45 * positive(color.g - color.r * 2) + 1.17 * min(pow4(0.55 * dot(color, color)), 3.5);
            break;
        case SurfaceMaterial::CopperLantern:
        {
            float brightness = luma(color);
            copperBlock();
            if (color.g - color.r > 0.2 && abs(color.r - color.b) < 0.1 || brightness > 0.8)
                emission = 4 * brightness;
            break;
        }
        case SurfaceMaterial::Chain:
            lanternMetal();
            break;
        case SurfaceMaterial::LitCandle:
            color *= 1 + 0.7 * pow2(max(-fromMiddle.y + 0.6, float(normal.y > 0.9) * 1.6));
            break;
        case SurfaceMaterial::Campfire:
            if (color.r > color.b && color.r - color.g < 0.15 && dot(color, color) < 1.4)
                oakWood();
            else if (color.r > color.b || dot(color, color) > 2.9)
                campfireFlame(3.5);
            break;
        case SurfaceMaterial::SoulCampfire:
            if (color.r > color.b)
                oakWood();
            else if (color.g - color.r > 0.05 || dot(color, color) > 2.9)
                campfireFlame(2.1);
            break;
        case SurfaceMaterial::UnlitCampfire:
            if (color.r > color.b)
                oakWood();
            break;
        case SurfaceMaterial::LitFurnace:
        {
            cobblestone();
            float brightness = dot(color, color);
            emission = 2.5 * brightness * positive(pow8(color.r) - color.b) + pow(brightness * 0.35, 32);
            color.r *= 1 + 0.1 * emission;
            break;
        }
        case SurfaceMaterial::LitSmoker:
            if (isFurnaceFire())
            {
                emission = 2.5 * dot(color, color);
                color.r *= 1.5;
            }
            else
                cobblestone();
            break;
        case SurfaceMaterial::LitBlastFurnace:
            if (isFurnaceFire())
            {
                emission = pow2(color.g) * (20 - 13.7 * float(color.b > 0.25));
                color.r *= 1.5;
            }
            else
                cobblestone();
            break;
        case SurfaceMaterial::Glowstone:
            emission = positive(color.g - 0.3) * 4.6;
            color.rg += emission * float2(0.15, 0.05);
            break;
        case SurfaceMaterial::SeaLantern:
        {
            smoothness = color.g;
            // Its middle is pale, so the pattern in it needs more contrast to show in this much light.
            float pale = smoothstep(0.4, 0.75, color.r);
            color = lerp(color, pow4(color) * float3(1.2, 1.3, 1.45), pale);
            emission = lerp(0.4, 2.4, pale) * fadingWithDistance();
            break;
        }
        case SurfaceMaterial::EndRod:
            if (dot(color, color) > 2)
            {
                emission = 3.3 * fadingWithDistance();
                color = pow2(color);
                color.g *= 0.95;
            }
            else if (fromBlockCenter() < 0.4376)
                color *= 1.8;
            break;
        case SurfaceMaterial::Beacon:
            beacon();
            break;
        case SurfaceMaterial::OchreFroglight:
            froglight(8);
            break;
        case SurfaceMaterial::VerdantFroglight:
            froglight(16);
            break;
        case SurfaceMaterial::PearlescentFroglight:
            froglight(24);
            break;
        case SurfaceMaterial::Sculk:
            if (sculk())
            {
                // Slow waves of light, the same all over a block.
                float2 block = floor(worldPosition.xz + 0.501) + floor(worldPosition.y + 0.501);
                float2 wave = block * 0.01 + frame.repetitions(10);
                emission = sculkGlow() * pow2(sampleNoise(wave).r * fastPow1_5(sampleNoise(wave * 0.5).r)) * 10.2;
            }
            break;
        case SurfaceMaterial::SculkShrieker:
            if (sculk())
            {
                float2 fromCenter = abs(placeInBlock.xz - 0.5);
                emission = sculkGlow() * 2;
                if (!isMoving && max(fromCenter.x, fromCenter.y) < 0.43)
                    emission += color.g * 7;
            }
            break;
        case SurfaceMaterial::ActiveSculkSensor:
            emission = sculkGlow() * 7 + 0.7;
            break;
        case SurfaceMaterial::CalibratedSculkSensor:
            if (!calibratedAmethyst() && sculk())
                emission = sculkGlow();
            break;
        case SurfaceMaterial::ActiveCalibratedSculkSensor:
            if (!calibratedAmethyst())
                emission = sculkGlow() * 7 + 0.7;
            break;
        }
    }
};
