// Rock and ground in ipbr.slang, also that of the Nether and the End.
implementing ipbr;

extension IpbrMaterial
{
    [mutating] void stone()
    {
        smoothness = pow4(color.g) * 2;
    }

    [mutating] void cobblestone()
    {
        smoothness = max(dot(color, color) * 0.17, 0.3 * color.g * float(color.g > color.b * 1.5));
    }

    [mutating] void deepslate()
    {
        smoothness = fastPow1_5(color.g) * 0.55;
    }

    [mutating] void snow()
    {
        smoothness = (1 - pow(color.g, 64) * 0.3) * 0.4;
        drainage = 1;
    }

    [mutating] void ice()
    {
        reflectance = WATER_REFLECTANCE;
        smoothness = 1 - 0.5 * pow2(color.g);
    }

    [mutating] void netherrack()
    {
        smoothness = pow2(color.r) * 1.5;
    }

    [mutating] void blackstone()
    {
        smoothness = color.r;
    }

    [mutating] void obsidian()
    {
        smoothness = positive(0.3 - abs(color.r - 0.3)) * 1.5;
    }

    [mutating] void cryingObsidian()
    {
        obsidian();
        float tears = easeOut4(positive(color.b - color.g * 6));
        float brightness = pow2(color.b);
        emission = (1.35 + pow4(brightness) * 7.5) * tears;
        color.r *= 1.15;
        addedGlow = tears * min(positive(brightness * 0.7 - 0.1) * 1.3, 0.5);
    }

    [mutating] void endStone()
    {
        smoothness = pow4(color.r) * 0.65;
    }

    [mutating] void evaluateGround()
    {
        switch (id)
        {
        case SurfaceMaterial::Stone:
        case SurfaceMaterial::StoneBricks:
        case SurfaceMaterial::Gravel:
            stone();
            break;
        case SurfaceMaterial::Cobblestone:
            cobblestone();
            break;
        case SurfaceMaterial::Granite:
            smoothness = pow4(color.r) * 0.75;
            break;
        case SurfaceMaterial::PolishedGranite:
            smoothness = 0.1 + color.r * 0.4;
            break;
        case SurfaceMaterial::Diorite:
            smoothness = pow4(color.g) * 0.5;
            break;
        case SurfaceMaterial::PolishedDiorite:
            smoothness = pow2(color.g) * 0.7;
            break;
        case SurfaceMaterial::Andesite:
            smoothness = pow4(color.g) * 1.3;
            break;
        case SurfaceMaterial::PolishedAndesite:
            smoothness = pow2(color.g);
            break;
        case SurfaceMaterial::Deepslate:
        case SurfaceMaterial::PolishedDeepslate:
            deepslate();
            break;
        case SurfaceMaterial::ReinforcedDeepslate:
            if (abs(color.r - color.g) < 0.01)
                deepslate();
            else if (sculk())
                emission = 0.15;
            break;
        case SurfaceMaterial::Tuff:
            smoothness = color.r * 0.4;
            break;
        case SurfaceMaterial::Calcite:
            smoothness = 1 - color.g * 0.5;
            break;
        case SurfaceMaterial::Dripstone:
            smoothness = pow2(luma(color)) * 0.9 + 0.1;
            break;
        case SurfaceMaterial::Sulfur:
            smoothness = pow4(max3(color.r, color.g, color.b)) * 0.35;
            break;
        case SurfaceMaterial::PolishedSulfur:
            smoothness = pow4(max3(color.r, color.g, color.b)) * 0.8;
            break;
        case SurfaceMaterial::Cinnabar:
            smoothness = pow4(color.r) * 0.7;
            break;
        case SurfaceMaterial::PolishedCinnabar:
            smoothness = fastPow1_5(color.r) * 0.7;
            break;
        case SurfaceMaterial::Bedrock:
            smoothness = color.b * 0.2 + 0.1;
            break;
        case SurfaceMaterial::SnowyGrassBlock:
            if (dot(color, color) > 1.5)
                snow();
            break;
        case SurfaceMaterial::WetFarmland:
            if (normal.y > 0.99)
                smoothness = clamp(pow4(1 - color.r) * 2.5, 0.5, 1);
            break;
        case SurfaceMaterial::Clay:
            smoothness = pow4(color.g) * 0.5;
            break;
        case SurfaceMaterial::Sand:
            // The bright grains glitter. In a mod's white sand all of them are, and it would shine like water.
            smoothness = min(pow(color.g, 16) * 2 * (1 - 0.75 * smoothstep(0.78, 0.92, color.b)), 0.55);
            drainage = 1;
            break;
        case SurfaceMaterial::RedSand:
            smoothness = pow(color.r, 10);
            drainage = 1;
            break;
        case SurfaceMaterial::Sandstone:
            smoothness = pow4(color.g) * 0.5;
            break;
        case SurfaceMaterial::RedSandstone:
            smoothness = pow4(color.r) * 0.35;
            break;
        case SurfaceMaterial::Snow:
            snow();
            break;
        case SurfaceMaterial::PackedIce:
        case SurfaceMaterial::BlueIce:
            ice();
            break;
        case SurfaceMaterial::IceCrystal:
            ice();
            emission = pow2(pow2(color.g) * 2 + color.b) * 0.1;
            emission *= fastPow1_5(positive(1 - fromBlockCenter())) * 1.8;
            color = lerp(color, float3(0.5, 0.75, 1), min(0.5, 0.5 * emission));
            break;
        }
    }

    // The Nether and the End.
    [mutating] void evaluateOtherworldly()
    {
        switch (id)
        {
        case SurfaceMaterial::Netherrack:
            netherrack();
            break;
        case SurfaceMaterial::CrimsonNylium:
            if (color.g == color.b && color.g > 0.0001 && color.r < 0.522)
                netherrack();
            else
                smoothness = color.r * 0.5;
            break;
        case SurfaceMaterial::WarpedNylium:
            if (color.g == color.b && color.g > 0.0001)
                netherrack();
            else
                smoothness = color.g * 0.5;
            break;
        case SurfaceMaterial::Blackstone:
            blackstone();
            break;
        case SurfaceMaterial::GildedBlackstone:
            if (color.r > color.b * 3)
            {
                rawGoldBlock();
                glowAsOre(color.g * 1.5);
            }
            else
                blackstone();
            break;
        case SurfaceMaterial::Basalt:
            smoothness = color.r * 0.45;
            break;
        case SurfaceMaterial::SoulSand:
            smoothness = color.r * 0.4;
            break;
        case SurfaceMaterial::MagmaBlock:
            if (color.g > 0.22)
            {
                emission = pow4(color.r) * 4;
                addedGlow = emission * 0.075;
                drainage = color.g * 4;
                color.gb *= max(2 - 11 * pow2(color.g), 0.5);
            }
            else
            {
                netherrack();
                emission = 0.2;
            }
            break;
        case SurfaceMaterial::NetherBricks:
        {
            float factor = smooth(atMost1(color.r * 1.5));
            smoothness = factor > 0.12 ? factor : factor * 0.5;
            break;
        }
        case SurfaceMaterial::RedNetherBricks:
            smoothness = color.r * (color.r > 0.215 ? 0.9 : 0.225);
            break;
        case SurfaceMaterial::NetherGoldOre:
            if (color.g != color.b)
            {
                rawGoldBlock();
                glowAsOre(color.g * 1.5);
            }
            else
                netherrack();
            break;
        case SurfaceMaterial::NetherQuartzOre:
            if (color.g != color.b)
            {
                quartzBlock();
                glowAsOre(pow2(color.b * 1.6));
            }
            else
                netherrack();
            break;
        case SurfaceMaterial::AncientDebris:
            smoothness = pow2(color.r);
            glowAsOre(1.5 + 0.6 * min(pow2(color.g * 6), 8), 0.75);
            break;
        case SurfaceMaterial::Obsidian:
            obsidian();
            break;
        case SurfaceMaterial::CryingObsidian:
            cryingObsidian();
            break;
        case SurfaceMaterial::RespawnAnchor:
            cryingObsidian();
            emission += 0.2;
            break;
        case SurfaceMaterial::ChargedRespawnAnchor:
            cryingObsidian();
            if (normal.y > 0.9 && fromMiddleToEdge() < 0.754)
            {
                smoothness = 0;
                emission = pow2(color.r) * color.r * 16;
                addedGlow = 0;
            }
            else if (color.r + color.g > 1.3)
                emission = 4.5 * easeOut(positive(color.r + color.g - 1.3), 8);
            emission += 0.3;
            break;
        case SurfaceMaterial::EndStone:
            endStone();
            break;
        case SurfaceMaterial::Purpur:
            smoothness = pow2(color.r) * 0.6;
            break;
        case SurfaceMaterial::EndPortalFrame:
        case SurfaceMaterial::ActiveEndPortalFrame:
            if (abs(color.r - color.g - 0.05) < 0.10)
                endStone();
            else
                endPortalFrame();
            break;
        case SurfaceMaterial::LivingChorusFlower:
        {
            float brightness = dot(color, color);
            if (brightness > 1)
                emission = pow8(brightness * 0.33) + 0.2 * brightness;
            break;
        }
        case SurfaceMaterial::DeadChorusFlower:
        {
            float3 shade = texel();
            if (isColor(shade, 164, 157, 126) || isColor(shade, 201, 197, 176) || isColor(shade, 226, 221, 188)
                || isColor(shade, 153, 142, 95))
            {
                emission = pow4(min(luma(color), 0.75) / 0.75) * 2.5;
                color.gb *= 0.85;
            }
            else
                emission = positive(luma(color) - 0.5) * 3;
            break;
        }
        case SurfaceMaterial::DragonEgg:
        {
            // Vanilla's spots are a dark purple. Resource packs paint brighter ones, which need less to glow as much.
            static const float VANILLA_BLUE = 0.2;
            bool spot = min(color.r, color.b) > color.g * 1.5;
            emission = 1.25 + (spot ? 10 * pow2(VANILLA_BLUE / max(color.b, VANILLA_BLUE)) : 0);
            break;
        }
        }
    }

    [mutating] void endPortalFrame()
    {
        smoothness = 0.45;
        if (id != SurfaceMaterial::ActiveEndPortalFrame)
            return;

        float2 fromCenter = abs(placeInBlock.xz - 0.5);
        float farther = max(fromCenter.x, fromCenter.y);
        // The eye, and the green corners around it.
        if (farther < 0.2505)
        {
            smoothness = 0.5;
            emission = pow2(min(color.g, 0.25)) * 170 * (0.28 - farther);
        }
        else if (min(fromCenter.x, fromCenter.y) > 0.25 && isColor(color, 153, 198, 147))
        {
            emission = 1.4;
            color = float3(0.45, 1, 0.6);
        }
    }
};
