// Block entities, entities and items in ipbr.slang.
implementing ipbr;

// The handle of a tool.
bool isStick(float3 color)
{
    return isColor(color, 40, 30, 11) || isColor(color, 73, 54, 21) || isColor(color, 104, 78, 30)
        || isColor(color, 137, 103, 39);
}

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

    [mutating] void evaluateEntity()
    {
        switch (id)
        {
        case Material::Sign:
        {
            bool isText = tint.r + tint.g + tint.b <= 2.99 || blockLight > 0.999;
            if (!isText)
                break;

            highlightStrength = 0;
            bool hasGlowInk = blockLight > 0.99;
            if (hasGlowInk)
            {
                emission = 1;
                color *= length(color) + 0.5;
            }
            else
                color *= 5;
            break;
        }
        case Material::Chest:
            highlightSmoothness = pow2(color.g);
            break;
        case Material::EnderChest:
        {
            float factor = min(pow2(color.g), 0.25);
            highlightSmoothness = factor * 2;
            if (color.g > color.r || color.b > color.g)
                emission = pow2(factor) * 20;
            emission += 0.35;
            break;
        }
        // Its wind and the eye.
        case Material::Conduit:
            if (color.b > color.r)
                emission = color.r * 16;
            else if (color.r > color.b * 2.5)
            {
                emission = 20;
                color *= float3(1, 0.25, 0.1);
            }
            break;
        case Material::Bell:
            if (color.r + color.g > color.b + 0.5)
                goldBlock();
            else
                stone();
            break;
        case Material::CopperChest:
            copperBlock();
            break;
        case Material::EnchantingBook:
            highlightSmoothness = pow2(color.g) * 0.35;
            lightUpIf(color.b < 0.0001 && color.r > color.g, color.g * 3.5);
            break;
        case Material::EndCrystal:
            if (color.g * 1.2 < color.r)
            {
                emission = 12 * color.g;
                color.r *= 1.1;
            }
            break;
        case Material::LightningBolt:
            color = float3(1, 1.1, 1.4);
            emission = 0.5;
            break;
        // With red eyes.
        case Material::IronGolem:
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
        case Material::Blaze:
            emission = min(color.r, 0.7) * 1.4;
            lightUpIf(abs(dot(color, color) - 1.5) > 1.4, 5);
            break;
        case Material::Creeper:
            emission = positive(color.b - color.g - color.r) * 10;
            break;
        case Material::Drowned:
            lightUpIf(isColor(color, 143, 241, 215) || isColor(color, 49, 173, 183) || isColor(color, 101, 224, 221)
                || isColor(color, 164, 255, 247) || isColor(color, 116, 255, 254) || isColor(color, 56, 199, 210),
                2.5);
            break;
        case Material::Guardian:
            if (maxDifference(color) < 0.1 && color.b > 0.5 && color.b < 0.88)
            {
                emission = pow2(fastPow1_5(color.b)) * 5;
                color *= color;
            }
            break;
        case Material::ElderGuardian:
            if (isColor(color, 203, 177, 165) || isColor(color, 214, 155, 126))
            {
                emission = pow2(fastPow1_5(color.b)) * 10;
                color.r *= 1.2;
            }
            break;
        case Material::Endermite:
            if (isColor(color, 87, 23, 50))
            {
                emission = 8;
                color *= color;
            }
            break;
        case Material::Ghast:
            emission = positive(color.r - color.g - color.b) * 6;
            break;
        case Material::GlowSquid:
            emission = pow4(min(dot(color, color) * 0.65, 1.5)) + 0.45;
            break;
        case Material::MagmaCube:
            emission = color.g * 6;
            break;
        case Material::Stray:
            lightUpIf(isColor(color, 230, 242, 246) && uv.y > 0.35, 1.75);
            break;
        case Material::Vex:
            emission = pow4(color.r) * 3.5 + 0.5;
            break;
        case Material::Witch:
            lightUpIf(color.g * 1.5 > color.b + color.r, 2 * color.g);
            break;
        case Material::Wither:
            lightUpIf(dot(color, color) > 1, 3);
            break;
        case Material::ExperienceOrb:
            emission = 7.5;
            color *= color;
            break;
        case Material::Allay:
            if (isEntityTexture())
                emission = color.r > 0.9 && color.b > 0.9 ? 5 + color.g : color.g;
            break;
        case Material::EntityFlame:
            emission = 1.3;
            break;
        case Material::Minecart:
            if (isEntityTexture() && color.r * color.g * color.b + color.b > 0.3)
            {
                ironBlock();
                smoothness *= 0.6;
            }
            break;
        case Material::Bogged:
            lightUpIf(isColor(color, 239, 254, 194), 2.5);
            break;
        // The white of their eyes is the one next to their skin.
        case Material::Piglin:
            if (isEntityTexture() && (isColor(color, 255, 255, 255) || isColor(color, 255, 242, 246)))
            {
                float3 next = texel(int2(1, 0));
                lightUpIf(isColor(next, 201, 130, 101) || isColor(next, 241, 158, 152) || isColor(next, 223, 127, 119)
                    || isColor(next, 165, 99, 80) || isColor(next, 213, 149, 122) || isColor(next, 255, 255, 255), 1);
            }
            break;
        case Material::Creaking:
            glowOrange();
            break;
        // Likewise its eyes.
        case Material::Parched:
            if (isColor(color, 254, 235, 194))
            {
                float3 below = texel(int2(0, 1));
                lightUpIf(isColor(below, 135, 126, 118) || isColor(below, 106, 103, 98), 1.75);
            }
            break;
        case Material::ZombieNautilus:
            lightUpIf(isColor(color, 143, 241, 215) || isColor(color, 101, 224, 221), 1.5);
            break;
        case Material::DragonFireball:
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
        switch (id)
        {
        case Material::ArmorTrim:
            polish(0.5);
            highlightStrength = 2;
            break;
        case Material::WoodenTool:
            sprucePlanks();
            polish(min(highlightSmoothness, 0.4));
            break;
        case Material::StoneTool:
            if (isStick(color))
                sprucePlanks();
            else
                stone();
            break;
        case Material::IronTool:
            if (isStick(color))
                sprucePlanks();
            else
                ironBlock();
            break;
        case Material::GoldenTool:
            if (isStick(color))
                sprucePlanks();
            else
                goldBlock();
            break;
        case Material::DiamondTool:
            if (isStick(color))
                sprucePlanks();
            else
                diamondBlock();
            break;
        case Material::NetheriteTool:
            fresnel = Fresnel::Intense;
            highlightSmoothness = atMost1(color.b * 1.65);
            highlightStrength = highlightSmoothness * 2;
            smoothness = pow2(highlightSmoothness) * 0.5;
            break;
        case Material::CopperTool:
            copperBlock();
            smoothness *= 0.5;
            break;
        case Material::Trident:
            polish(color.g);
            break;
        case Material::Shield:
            polish(min(color.r * color.g * color.b * 4, 0.7) * 0.7);
            highlightStrength = smoothness * 3;
            break;
        case Material::TurtleHelmet:
            polish(color.g * 0.7);
            highlightStrength = smoothness * 3;
            break;
        case Material::Bucket:
            if (maxDifference(color) < 0.01)
                ironBlock();
            else
            {
                polish(color.b);
                highlightStrength = color.b * 2;
            }
            break;
        case Material::LavaBucket:
            if (color.r + color.g > color.b * 2)
            {
                emission = (color.r + color.g - color.b * 1.5) * 1.8;
                color.rg += color.b * float2(0.4, 0.15);
                color.b *= 0.8;
            }
            else
                ironBlock();
            break;
        case Material::SpectralArrow:
            emission = 1;
            break;
        case Material::EndCrystalItem:
            if (color.g < color.r)
            {
                emission = 3;
                color.r *= 1.1;
            }
            break;
        case Material::GlowingBottle:
            emission = color.b * 2;
            break;
        case Material::EnderPearl:
            polish(1);
            highlightStrength = 2;
            break;
        case Material::EnderEye:
            polish(1);
            highlightStrength = 2;
            emission = positive(color.g - color.b * 0.25);
            color = pow(color, 1 - 0.75 * emission);
            break;
        case Material::BlazeRod:
            emission = color.g;
            color = easeOut2(color);
            break;
        case Material::FireCharge:
            emission = positive(color.r + color.g - color.b * 0.5);
            break;
        case Material::GlowstoneDust:
            emission = dot(color, color) * 0.5 + 1;
            break;
        case Material::PrismarineCrystals:
            emission = fastPow1_5(color.r) * 2.5 + 0.2;
            break;
        case Material::AmethystShard:
            amethyst();
            break;
        case Material::EchoShard:
            emission = positive(color.b + color.g - color.r * 2);
            ironBlock();
            break;
        case Material::NetherStar:
            emission = pow2(color.r + color.g) * 0.5;
            break;
        case Material::ChorusFruit:
            emission = positive(color.b * 2 - color.r) * 1.5;
            break;
        // The sky on its dial glows.
        case Material::Clock:
            if (isColor(color, 255, 255, 0) || isColor(color, 204, 204, 0) || isColor(color, 73, 104, 216)
                || isColor(color, 58, 83, 172) || isColor(color, 108, 108, 137) || isColor(color, 86, 86, 109))
            {
                emission = 1;
                color += 0.1;
            }
            goldBlock();
            break;
        case Material::Compass:
            lightUpIf(color.r - 0.1 > color.b + color.g, color.r * 1.5);
            ironBlock();
            break;
        case Material::Totem:
            goldBlock();
            break;
        case Material::TrialKey:
            emission = abs(color.r - color.b) * 3;
            color = pow(color, 1 + 0.5 * sqrt(emission));
            break;
        // Its goggles.
        case Material::GhastHarness:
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
