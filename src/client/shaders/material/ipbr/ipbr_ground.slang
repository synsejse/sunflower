// Rock and ground in ipbr.slang, also that of the Nether and the End.
implementing ipbr;

extension IpbrMaterial
{
    [mutating] void stone()
    {
        polish(pow4(color.g) * 2, 0.77);
    }

    [mutating] void cobblestone()
    {
        polish(dot(color, color) * 0.17);
        highlightSmoothness = max(highlightSmoothness, 0.3 * color.g * float(color.g > color.b * 1.5));
    }

    [mutating] void deepslate()
    {
        polish(pow(color.g, 1.5) * 0.55);
        fresnel = Fresnel::Intense;
    }

    [mutating] void dirt()
    {
        highlightSmoothness = color.r * 0.1 + 0.1;
    }

    // Only smooth under the open sky, where it gets wet.
    [mutating] void keepDryInside()
    {
        smoothness *= positive(skyLight - 0.95) * 20;
    }

    [mutating] void snow()
    {
        polish((1 - pow(color.g, 64) * 0.3) * 0.4);
        highlightStrength = 2;
        evenHighlights(0.5);
        drainage = 1;
    }

    [mutating] void ice(float brightness)
    {
        fresnel = Fresnel::Intense;
        highlightSmoothness = 1 - 0.5 * brightness;
        highlightStrength = pow2(brightness) * 3.5;
        smoothness = brightness;
        grain = 0.33;
    }

    [mutating] void netherrack()
    {
        polish(pow2(color.r) * 1.5);
    }

    [mutating] void blackstone()
    {
        highlightSmoothness = color.r;
        smoothness = color.r * 0.65;
    }

    [mutating] void obsidian()
    {
        fresnel = Fresnel::Intense;
        float factor = positive(0.3 - abs(color.r - 0.3)) * 1.5;
        highlightSmoothness = atMost1(factor);
        highlightStrength = 2 + atMost1(factor * 2) * 1.5;
        smoothness = atMost1(factor + 0.07);
        grain = 1.25;
    }

    [mutating] void cryingObsidian()
    {
        obsidian();
        highlightStrength *= 0.5;
        float tears = easeOut4(positive(color.b - color.g * 6));
        float brightness = pow2(color.b);
        emission = (1.35 + pow4(brightness) * 7.5) * tears;
        color.r *= 1.15;
        addedGlow = tears * min(positive(brightness * 0.7 - 0.1) * 1.3, 0.5);
    }

    [mutating] void endStone()
    {
        highlightSmoothness = pow4(color.r) * 0.65;
        smoothness = highlightSmoothness * 0.6;
        grain = 0.66;
    }

    [mutating] void evaluateGround()
    {
        switch (id)
        {
        case SurfaceMaterial::Stone:
            stone();
            break;
        case SurfaceMaterial::StoneBricks:
            stone();
            grain = 0.66;
            break;
        case SurfaceMaterial::Cobblestone:
            cobblestone();
            break;
        case SurfaceMaterial::Granite:
            polish(pow4(color.r) * 0.75);
            break;
        case SurfaceMaterial::PolishedGranite:
            polish(0.1 + color.r * 0.4, 0.77);
            break;
        case SurfaceMaterial::Diorite:
            polish(pow4(color.g) * 0.5);
            evenHighlights(0.75);
            break;
        case SurfaceMaterial::PolishedDiorite:
            polish(pow2(color.g) * 0.7, 0.77);
            evenHighlights(0.75);
            break;
        case SurfaceMaterial::Andesite:
            polish(pow4(color.g) * 1.3);
            break;
        case SurfaceMaterial::PolishedAndesite:
            polish(pow2(color.g), 0.77);
            break;
        case SurfaceMaterial::Deepslate:
            deepslate();
            break;
        case SurfaceMaterial::PolishedDeepslate:
            deepslate();
            grain = 0.77;
            break;
        case SurfaceMaterial::ReinforcedDeepslate:
            if (abs(color.r - color.g) < 0.01)
                deepslate();
            else if (sculk())
                emission = 0.15;
            break;
        case SurfaceMaterial::Tuff:
            polish(color.r * 0.4);
            break;
        case SurfaceMaterial::Calcite:
            polish(1 - color.g * 0.5);
            highlightStrength = pow2(color.g) + 1;
            evenHighlights(0.75);
            break;
        case SurfaceMaterial::Dripstone:
            polish(pow2(luma(color)) * 0.9 + 0.1, 0.66);
            break;
        case SurfaceMaterial::Sulfur:
            polish(pow4(max3(color.r, color.g, color.b)) * 0.35);
            break;
        case SurfaceMaterial::PolishedSulfur:
            polish(pow4(max3(color.r, color.g, color.b)) * 0.8, 0.77);
            break;
        case SurfaceMaterial::Cinnabar:
            polish(pow4(color.r) * 0.7);
            break;
        case SurfaceMaterial::PolishedCinnabar:
            polish(fastPow1_5(color.r) * 0.7, 0.5);
            break;
        case SurfaceMaterial::Bedrock:
            polish(color.b * 0.2 + 0.1, 1.5);
            break;
        case SurfaceMaterial::Dirt:
            dirt();
            break;
        case SurfaceMaterial::GrassBlock:
            // Only the grass on it is tinted.
            if (tint.b < 0.98)
                highlightSmoothness = pow2(color.g);
            else
                dirt();
            break;
        case SurfaceMaterial::SnowyGrassBlock:
            if (dot(color, color) > 1.5)
                snow();
            else
                dirt();
            break;
        case SurfaceMaterial::WetFarmland:
            if (normal.y > 0.99)
            {
                highlightSmoothness = clamp(pow4(1 - color.r) * 2.5, 0.5, 1);
                highlightStrength = 0.5 + pow2(highlightSmoothness);
                smoothness = pow2(highlightSmoothness) * 0.5;
            }
            else
                dirt();
            break;
        case SurfaceMaterial::Gravel:
            stone();
            keepDryInside();
            grain = 1.25;
            break;
        case SurfaceMaterial::Clay:
            highlightSmoothness = atMost1(pow4(color.g) * 0.5);
            highlightStrength = 2;
            smoothness = highlightSmoothness * 0.7;
            keepDryInside();
            grain = 0.77;
            break;
        case SurfaceMaterial::Sand:
            polish(pow(color.g, 16) * 2);
            highlightStrength = 2;
            evenHighlights(0.5);
            keepDryInside();
            drainage = 1;
            break;
        case SurfaceMaterial::RedSand:
            polish(pow(color.r, 10), 0.77);
            highlightStrength = 2;
            drainage = 1;
            break;
        case SurfaceMaterial::Sandstone:
            polish(pow4(color.g) * 0.5, 0.77);
            highlightStrength = 2;
            evenHighlights(0.5);
            break;
        case SurfaceMaterial::RedSandstone:
            polish(pow4(color.r) * 0.35, 0.5);
            highlightStrength = 2;
            break;
        case SurfaceMaterial::Snow:
            snow();
            break;
        case SurfaceMaterial::PackedIce:
            ice(pow2(color.g));
            break;
        case SurfaceMaterial::BlueIce:
            ice(atMost1(pow2(color.g) * 1.38));
            smoothness = fastPow1_5(color.g);
            break;
        case SurfaceMaterial::IceCrystal:
            ice(pow2(color.g));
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
                polish(color.r * 0.5, 0.77);
            break;
        case SurfaceMaterial::WarpedNylium:
            if (color.g == color.b && color.g > 0.0001)
                netherrack();
            else
                polish(color.g * 0.5, 0.77);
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
            polish(color.r * 0.45, 0.77);
            break;
        case SurfaceMaterial::SoulSand:
            highlightSmoothness = color.r * 0.4;
            smoothness = color.r * 0.25;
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
            polish(factor > 0.12 ? factor : factor * 0.5);
            break;
        }
        case SurfaceMaterial::RedNetherBricks:
            polish(color.r * (color.r > 0.215 ? 0.9 : 0.225), 0.77);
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
            polish(pow2(color.r), 1.5);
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
                highlightStrength = 0;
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
            polish(pow2(color.r) * 0.6, 0.5);
            highlightStrength = 2;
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
                emission = pow4(min(luma(color), 0.75) / 0.75) * 6.5;
                color.gb *= 0.85;
            }
            else
                emission = positive(luma(color) - 0.5) * 3;
            break;
        }
        case SurfaceMaterial::DragonEgg:
            emission = float(color.b > 0.1) * 10 + 1.25;
            break;
        }
    }

    [mutating] void endPortalFrame()
    {
        highlightSmoothness = 0.25;
        smoothness = 0.45;
        if (id != SurfaceMaterial::ActiveEndPortalFrame)
            return;

        float2 fromCenter = abs(frac(worldPosition.xz) - 0.5);
        float farther = max(fromCenter.x, fromCenter.y);
        // The eye, and the green corners around it.
        if (farther < 0.2505)
        {
            polish(0.5);
            emission = pow2(min(color.g, 0.25)) * 170 * (0.28 - farther);
        }
        else if (min(fromCenter.x, fromCenter.y) > 0.25 && isColor(color, 153, 198, 147))
        {
            emission = 1.4;
            color = float3(0.45, 1, 0.6);
        }
    }
};
