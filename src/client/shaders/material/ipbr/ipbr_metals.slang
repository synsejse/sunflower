// Metals, gems and their ores in ipbr.slang.
implementing ipbr;

// From red at 0 over green and blue back to red at 1.
float hue(float3 color)
{
    static const float4 K = float4(0, -1.0 / 3, 2.0 / 3, -1);
    float4 p = color.b <= color.g ? float4(color.gb, K.xy) : float4(color.bg, K.wz);
    float4 q = p.x <= color.r ? float4(color.r, p.yzx) : float4(p.xyw, color.r);
    float range = q.x - min(q.w, q.y);
    return abs(q.z + (q.w - q.y) / (6 * range + 1e-10));
}

extension IpbrMaterial
{
    [mutating] void ironBlock()
    {
        fresnel = Fresnel::Intense;
        polish(pow4(color.r), 0.33);
        highlightStrength = highlightSmoothness * 3;
        color *= 0.6 + 0.5 * luma(color);
    }

    [mutating] void rawIronBlock()
    {
        fresnel = Fresnel::Intense;
        highlightSmoothness = pow4(color.r) * 0.7;
        smoothness = highlightSmoothness * 0.6;
    }

    [mutating] void copperBlock()
    {
        fresnel = Fresnel::Copper;
        polish(pow4(color.r) + pow2(positive(color.g - color.r * 0.5)) * 0.3, 0.5);
        color *= atMost1(0.6 + 0.7 * luma(color));
    }

    [mutating] void rawCopperBlock()
    {
        fresnel = Fresnel::Copper;
        highlightSmoothness = atMost1(pow2(color.r + color.g * 0.25) * 0.4);
        smoothness = atMost1(pow2(highlightSmoothness) * 2);
    }

    [mutating] void copperBulb()
    {
        bool isLamp = abs(hue(color) - 0.09722) < 0.04305 && max3(color.r, color.g, color.b) > 0.7;
        if (isLamp)
        {
            highlightSmoothness = 0.75;
            smoothness = 0.35;
            float centerGlow = pow2(positive(1 - 1.7 * pow4(fromMiddleSquared())));
            emission = (pow2(blockLight) + 0.3 * color.r) * (0.7 + 2 * pow2(centerGlow));
        }
        else if (color.r > 2.5 * (color.g + color.b))
        {
            emission = 4;
            color *= color;
        }
        else
            copperBlock();
    }

    [mutating] void goldBlock()
    {
        fresnel = Fresnel::Gold;
        float brightness = pow4(color.g);
        highlightSmoothness = atMost1(max(color.g, 0.8) - brightness * 0.5);
        highlightStrength = 3.5 * max(brightness, 0.2);
        smoothness = brightness;
        color *= 0.5 + 0.4 * luma(color);
        grain = 0.33;
    }

    [mutating] void rawGoldBlock()
    {
        fresnel = Fresnel::Gold;
        highlightSmoothness = pow4(color.g);
        smoothness = 0.5 * (highlightSmoothness + color.b);
    }

    [mutating] void redstoneBlock()
    {
        fresnel = Fresnel::Redstone;
        float factor = pow2(color.r);
        highlightSmoothness = 0.4;
        highlightStrength = factor + 0.2;
        smoothness = factor * 0.5 + 0.1;
        grain = 0.77;
    }

    [mutating] void diamondBlock()
    {
        fresnel = Fresnel::Intense;
        float factor = max(color.g, 0.8);
        highlightSmoothness = factor - pow4(color.g) * 0.4;
        highlightStrength = 3 * max(pow8(factor), 0.2);
        smoothness = pow4(factor) * 0.75;
        color *= 0.7 + 0.4 * luma(color);
        grain = 0.5;
    }

    [mutating] void emeraldBlock()
    {
        fresnel = Fresnel::Intense;
        float factor = pow2(easeOut4(luma(color)));
        highlightSmoothness = factor - pow4(factor) * 0.4;
        highlightStrength = 3 * pow4(factor);
        smoothness = pow4(factor) * 0.75;
        grain = 0.5;
    }

    [mutating] void lapisBlock()
    {
        polish(pow2(color.b) * 0.8, 0.5);
    }

    [mutating] void amethyst()
    {
        fresnel = Fresnel::Intense;
        smoothness = pow2(color.r);
        highlightSmoothness = 0.8 - smoothness * 0.3;
        highlightStrength = smoothness * 3;
    }

    [mutating] void quartzBlock()
    {
        fresnel = Fresnel::Intense;
        smoothness = pow8(color.g);
        highlightSmoothness = color.g - smoothness * 0.5;
        highlightStrength = 3.5 * smoothness;
        evenHighlights(0.5);
        grain = 0.5;
    }

    // The rock around an ore.
    [mutating] void hostRock(bool isDeepslate)
    {
        if (isDeepslate)
            deepslate();
        else
            stone();
    }

    // Stone's ores have some texels of rock that are as colorful as the metal, but none of them are this bright or
    // dark.
    bool isUnlikeRock()
    {
        return color.r + color.g > 1.9 || color.r + color.g + color.b < 1.9;
    }

    [mutating] void glowAsOre(float strength, float saturation = 0)
    {
        if (!frame.has(Feature::GlowingOres))
            return;

        emission = strength;
        if (saturation > 0)
            color *= pow(color, saturation);
    }

    [mutating] void glowAsRedstoneOre(float strength, float otherChannels)
    {
        emission = color.r * fastPow1_5(color.r) * strength;
        color.gb *= otherChannels;
    }

    [mutating] void evaluateMetal()
    {
        switch (id)
        {
        case SurfaceMaterial::IronBars:
            ironBlock();
            break;
        case SurfaceMaterial::IronBlock:
            ironBlock();
            color *= max(color.r, 0.85) * 0.9;
            break;
        case SurfaceMaterial::IronDoor:
            ironBlock();
            color *= 0.9;
            break;
        case SurfaceMaterial::RawIronBlock:
            rawIronBlock();
            break;
        case SurfaceMaterial::IronOre:
        case SurfaceMaterial::DeepslateIronOre:
            if (color.r == color.g)
            {
                hostRock(id == SurfaceMaterial::DeepslateIronOre);
                break;
            }

            rawIronBlock();
            if (color.r - color.b > 0.15)
                glowAsOre(fastPow1_5(color.r) * 1.5, 0.5);
            break;
        case SurfaceMaterial::CopperBlock:
            copperBlock();
            break;
        case SurfaceMaterial::RawCopperBlock:
            rawCopperBlock();
            break;
        case SurfaceMaterial::CopperOre:
        case SurfaceMaterial::DeepslateCopperOre:
        {
            bool isDeepslate = id == SurfaceMaterial::DeepslateCopperOre;
            if (color.r == color.g)
            {
                hostRock(isDeepslate);
                break;
            }

            rawCopperBlock();
            if (max(color.r * 0.5, color.g) - color.b > 0.05 && (isDeepslate || isUnlikeRock()))
                glowAsOre(color.r * 2 + 0.7, 1);
            break;
        }
        case SurfaceMaterial::BrightCopperBulb:
            copperBulb();
            break;
        case SurfaceMaterial::DimCopperBulb:
            copperBulb();
            emission *= 0.85;
            break;
        case SurfaceMaterial::GoldBlock:
            goldBlock();
            break;
        case SurfaceMaterial::RawGoldBlock:
            rawGoldBlock();
            break;
        case SurfaceMaterial::GoldOre:
        case SurfaceMaterial::DeepslateGoldOre:
        {
            bool isDeepslate = id == SurfaceMaterial::DeepslateGoldOre;
            bool isBright = color.g - color.b > 0.15 || color.r > 0.99;
            bool isGold = isDeepslate ? color.r != color.g || color.r > 0.99 : isBright && isUnlikeRock();
            if (!isGold)
            {
                hostRock(isDeepslate);
                break;
            }

            rawGoldBlock();
            if (isBright)
                glowAsOre(color.r + 1, 1);
            break;
        }
        case SurfaceMaterial::RedstoneBlock:
            redstoneBlock();
            break;
        case SurfaceMaterial::RedstoneOre:
        case SurfaceMaterial::DeepslateRedstoneOre:
        case SurfaceMaterial::LitRedstoneOre:
        case SurfaceMaterial::LitDeepslateRedstoneOre:
            if (color.r - color.g <= 0.2)
            {
                hostRock(id == SurfaceMaterial::DeepslateRedstoneOre || id == SurfaceMaterial::LitDeepslateRedstoneOre);
                break;
            }

            redstoneBlock();
            if (id == SurfaceMaterial::LitRedstoneOre)
                glowAsRedstoneOre(4.5, 0.1);
            else if (id == SurfaceMaterial::LitDeepslateRedstoneOre)
                glowAsRedstoneOre(4.7, 0.05);
            else if (frame.has(Feature::GlowingOres))
                glowAsRedstoneOre(4, 0.1);
            break;
        case SurfaceMaterial::DiamondBlock:
            diamondBlock();
            break;
        case SurfaceMaterial::DiamondOre:
        case SurfaceMaterial::DeepslateDiamondOre:
            if (color.b / color.r > 1.5 || color.b > 0.8)
            {
                diamondBlock();
                glowAsOre(color.g + 1.5, 1);
            }
            else
                hostRock(id == SurfaceMaterial::DeepslateDiamondOre);
            break;
        case SurfaceMaterial::EmeraldBlock:
            emeraldBlock();
            break;
        case SurfaceMaterial::EmeraldOre:
        case SurfaceMaterial::DeepslateEmeraldOre:
            if (maxDifference(color) > 0.4 || color.b > 0.85)
            {
                emeraldBlock();
                glowAsOre(2, 1);
            }
            else
                hostRock(id == SurfaceMaterial::DeepslateEmeraldOre);
            break;
        case SurfaceMaterial::LapisBlock:
            lapisBlock();
            break;
        case SurfaceMaterial::LapisOre:
        case SurfaceMaterial::DeepslateLapisOre:
            if (color.r == color.g)
            {
                hostRock(id == SurfaceMaterial::DeepslateLapisOre);
                break;
            }

            lapisBlock();
            polish(smoothness * 0.5);
            if (color.b - color.r > 0.2)
                glowAsOre(2, 1);
            break;
        case SurfaceMaterial::AmethystBlock:
            amethyst();
            color *= 0.7 + 0.3 * luma(color);
            grain = 0.66;
            break;
        case SurfaceMaterial::AmethystCluster:
            amethyst();
            grain = 0.66;
            if (!frame.has(Feature::GlowingOres))
                break;

            emission = pow2(positive(1 - fromBlockCenter() * 1.85) * color.g) * 7;
            if (isColor(color, 254, 203, 230))
                emission = pow(emission, positive(1 - 0.2 * positive(emission - 1)));
            color.g *= 1 - emission * 0.07;
            emission *= 1.3;
            break;
        case SurfaceMaterial::QuartzBlock:
            quartzBlock();
            break;
        case SurfaceMaterial::CoalBlock:
            polish(dot(color, float3(0.5)));
            break;
        case SurfaceMaterial::NetheriteBlock:
            polish(atMost1(pow2(color.r * 2)), 0.33);
            highlightStrength = highlightSmoothness * 2;
            break;
        }
    }
};
