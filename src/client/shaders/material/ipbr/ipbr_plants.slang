// Wood, plants and mushrooms in ipbr.slang.
implementing ipbr;

extension IpbrMaterial
{
    [mutating] void oakPlanks()
    {
        polish(pow2(dot(color, color)) * 0.105, 0.77);
    }

    [mutating] void oakWood()
    {
        polish(pow4(color.g) * 2.5);
    }

    [mutating] void sprucePlanks()
    {
        polish(pow2(dot(color, float3(0.3))), 0.66);
    }

    [mutating] void birchPlanks()
    {
        polish(pow4(color.g) * 0.55, 0.66);
    }

    [mutating] void junglePlanks()
    {
        polish(pow8(color.g) * 12, 0.66);
    }

    [mutating] void acaciaPlanks()
    {
        polish(pow4(color.r) * 0.45, 0.5);
    }

    [mutating] void darkOakPlanks()
    {
        polish(dot(color, float3(0.2)), 0.66);
    }

    [mutating] void mangrovePlanks()
    {
        polish(pow2(color.r) * 0.5);
    }

    [mutating] void cherryPlanks()
    {
        polish(pow4(color.g) * 0.5, 0.66);
    }

    [mutating] void paleOakPlanks()
    {
        polish(pow2(color.g) * 0.22, 0.66);
    }

    [mutating] void paleOakWood()
    {
        polish(pow2(color.g) * 0.7);
    }

    [mutating] void crimsonPlanks()
    {
        polish(pow2(color.r) * 0.5, 0.77);
    }

    [mutating] void warpedPlanks()
    {
        polish(pow2(color.g) * 0.5, 0.77);
    }

    // Logs look like planks where they were cut.
    [mutating] void evaluateWood()
    {
        switch (id)
        {
        case SurfaceMaterial::OakPlanks:
            oakPlanks();
            break;
        case SurfaceMaterial::OakLog:
            if (color.g > 0.48 || color.b > 0.25 || isColor(color, 126, 98, 55) || isColor(color, 150, 116, 65))
                oakPlanks();
            else
                oakWood();
            break;
        case SurfaceMaterial::SprucePlanks:
            sprucePlanks();
            break;
        case SurfaceMaterial::SpruceLog:
            if (color.g > 0.25)
                sprucePlanks();
            else
                polish(pow2(color.g) * 2.5);
            break;
        case SurfaceMaterial::BirchPlanks:
            birchPlanks();
            break;
        case SurfaceMaterial::BirchLog:
            if (color.r - color.b > 0.15)
                birchPlanks();
            else
                polish(pow2(color.g) * 0.25, 1.25);
            break;
        case SurfaceMaterial::JunglePlanks:
            junglePlanks();
            break;
        case SurfaceMaterial::JungleLog:
            if (color.g > 0.405)
                junglePlanks();
            else
                polish(pow4(color.g) * 5, 0.77);
            break;
        case SurfaceMaterial::AcaciaPlanks:
            acaciaPlanks();
            break;
        case SurfaceMaterial::AcaciaLog:
            if (color.r - color.b > 0.2)
                acaciaPlanks();
            else
                polish(pow2(color.b) * 1.3, 0.66);
            break;
        case SurfaceMaterial::DarkOakPlanks:
            darkOakPlanks();
            break;
        case SurfaceMaterial::DarkOakLog:
            if (color.r - color.g > 0.08 || isColor(color, 48, 30, 14))
                darkOakPlanks();
            else
                polish(color.r * 0.4);
            break;
        case SurfaceMaterial::MangrovePlanks:
            mangrovePlanks();
            break;
        case SurfaceMaterial::MangroveLog:
            if (color.r - color.g > 0.2)
                mangrovePlanks();
            else
                polish(pow2(color.r) * 0.6);
            break;
        case SurfaceMaterial::CherryPlanks:
            cherryPlanks();
            break;
        case SurfaceMaterial::CherryLog:
            if (color.g > 0.33)
                cherryPlanks();
            else
                polish(pow2(color.r));
            break;
        case SurfaceMaterial::PaleOakPlanks:
            paleOakPlanks();
            break;
        case SurfaceMaterial::PaleOakLog:
            if (color.g > 0.45)
                paleOakPlanks();
            else
                paleOakWood();
            break;
        case SurfaceMaterial::CreakingHeart:
            paleOakWood();
            break;
        case SurfaceMaterial::ActiveCreakingHeart:
            paleOakWood();
            if (color.r + color.g > color.b * 4)
                emission = pow2(color.r) * 2.5 + 0.2;
            break;
        case SurfaceMaterial::Resin:
            polish(color.r * 0.25);
            break;
        case SurfaceMaterial::BambooPlanks:
            highlightSmoothness = color.r * 0.3;
            smoothness = color.r * 0.25;
            break;
        case SurfaceMaterial::CrimsonPlanks:
            crimsonPlanks();
            break;
        case SurfaceMaterial::CrimsonStem:
            if (color.r / color.b > 2.5)
            {
                emission = pow2(color.r) * 6.5;
                color.gb *= 0.5;
            }
            else
                crimsonPlanks();
            break;
        case SurfaceMaterial::WarpedPlanks:
            warpedPlanks();
            break;
        case SurfaceMaterial::WarpedStem:
            if (color.r < 0.37 * color.b || color.r + color.g * 3 < 3.4 * color.b)
                emission = pow2(color.g + 0.2 * color.b) * 4.5 + 0.15;
            else
                warpedPlanks();
            break;
        case SurfaceMaterial::NoteBlock:
            polish(color.r * 0.5, 0.66);
            break;
        case SurfaceMaterial::Barrel:
            cobblestone();
            grain = 0.66;
            break;
        }
    }

    // Plants stand diagonally, the pot around them doesn't.
    bool isPot()
    {
        return abs(abs(normal.x) - 0.5) >= 0.4;
    }

    [mutating] void torchflower()
    {
        subsurface = 1;
        if (color.r + color.g > color.b + 1.1)
            emission = 0.8;
        else if (color.r > color.g + color.b)
            emission = 0.2;
    }

    [mutating] void openEyeblossom()
    {
        subsurface = 1;
        glowOrange();
    }

    // The middle of the flower, and the eyes of a creaking.
    [mutating] void glowOrange()
    {
        if (color.r <= 0.7 || color.r <= color.g * 1.2 || color.g <= color.b * 2)
            return;

        emission = 5 * color.g;
        color *= color;
    }

    [mutating] void netherFungus()
    {
        if (color.r <= 0.91)
            return;

        emission = 3 * color.g;
        color.r *= 1.2;
        addedGlow = 0.1;
    }

    // The inside of huge mushrooms, which their caps and stems show where they were cut.
    bool isMushroomFlesh()
    {
        return color.r > color.g && color.g > color.b
            && (id == SurfaceMaterial::MushroomStem ? color.b < 0.6 : color.b > 0.37);
    }

    // `smoothness` is the share of it that reflections get.
    [mutating] void mushroomSkin(float amount, float smoothness)
    {
        highlightSmoothness = amount;
        highlightStrength = 1.5;
        this.smoothness = amount * smoothness;
        grain = 0.33;
    }

    [mutating] void evaluatePlant()
    {
        switch (id)
        {
        case SurfaceMaterial::Plant:
            subsurface = 1;
            break;
        case SurfaceMaterial::Leaves:
        {
            subsurface = 2;
            float factor = atMost1(pow2(color.g - 0.15 * (color.r + color.b)) * 2.5);
            highlightSmoothness = factor * 0.4;
            highlightStrength = (factor * 4 + 2) * (1 - pow4(grazing));
            break;
        }
        case SurfaceMaterial::Vine:
            subsurface = 3;
            highlightSmoothness = color.g * 0.5;
            highlightStrength = (color.g * 4 + 2) * (1 - pow4(grazing));
            break;
        case SurfaceMaterial::LilyPad:
            subsurface = 2;
            highlightStrength = atMost1(color.g * 2);
            highlightSmoothness = highlightStrength * 0.5;
            break;
        case SurfaceMaterial::Cactus:
            highlightStrength = easeOut2(color.r);
            highlightSmoothness = highlightStrength * 0.5;
            break;
        case SurfaceMaterial::Bamboo:
        {
            float3 shade = texel();
            bool isLeaf = isColor(shade, 55, 90, 21) || isColor(shade, 47, 69, 23) || isColor(shade, 82, 137, 25)
                || isColor(shade, 103, 161, 36) || isColor(shade, 69, 118, 22) || isColor(shade, 43, 62, 22)
                || isColor(shade, 105, 144, 34) || isColor(shade, 80, 117, 22) || isColor(shade, 148, 187, 79)
                || isColor(shade, 86, 129, 18);
            if (isLeaf)
                subsurface = 1;
            break;
        }
        case SurfaceMaterial::Torchflower:
            torchflower();
            break;
        case SurfaceMaterial::OpenEyeblossom:
            openEyeblossom();
            break;
        case SurfaceMaterial::FireflyBush:
            subsurface = 1;
            color *= 1.5;
            break;
        case SurfaceMaterial::GlowBerries:
            subsurface = 1;
            if (color.r > 0.64)
            {
                emission = color.r < 0.75 ? 2.5 : 8;
                color *= float3(1, 0.8, 0.6);
            }
            break;
        case SurfaceMaterial::NetherFungus:
            netherFungus();
            break;
        case SurfaceMaterial::PottedPlant:
            if (!isPot())
                subsurface = 1;
            break;
        case SurfaceMaterial::PottedTorchflower:
            if (!isPot())
                torchflower();
            break;
        case SurfaceMaterial::PottedOpenEyeblossom:
            if (!isPot())
                openEyeblossom();
            break;
        case SurfaceMaterial::PottedNetherFungus:
            if (!isPot())
                netherFungus();
            break;
        case SurfaceMaterial::BrownMushroomBlock:
            if (isMushroomFlesh())
                cobblestone();
            else
                mushroomSkin(pow2(color.r) * color.r * 0.8, 0.9);
            break;
        case SurfaceMaterial::RedMushroomBlock:
            if (isMushroomFlesh())
                cobblestone();
            else
                mushroomSkin(atMost1(pow2(color.g) + 0.25), 0.7);
            break;
        case SurfaceMaterial::MushroomStem:
            if (isMushroomFlesh())
                cobblestone();
            else
                mushroomSkin(pow4(color.g), 0.5);
            break;
        case SurfaceMaterial::Shroomlight:
            emission = min(pow8(dot(color, color) * 0.6), 6) * 0.8 + 0.5;
            break;
        case SurfaceMaterial::GlowLichen:
        {
            if (!frame.has(Feature::GlowingOres))
                break;

            float brightness = dot(color, color);
            float darkness = pow2(1 - atMost1(skyLight * 2.9));
            emission = min(pow2(pow2(brightness) * brightness) * 1.4 + brightness * 0.9, 6);
            emission = lerp(emission, brightness * 1.5, atMost1(distance / 96)) * darkness;
            color.r *= 1 + 0.15 * darkness;
            break;
        }
        case SurfaceMaterial::LitSeaPickle:
            if (color.b > 0.5)
            {
                color.g *= 1.1;
                emission = 5;
            }
            break;
        case SurfaceMaterial::Coral:
            highlightSmoothness = length(color) * 0.2;
            smoothness = length(color) * 0.15;
            grain = 0.66;
            break;
        case SurfaceMaterial::Pumpkin:
            highlightSmoothness = color.g * 0.25;
            break;
        case SurfaceMaterial::JackOLantern:
            highlightSmoothness = color.g * 0.25;
            if (color.b > 0.28 && color.r > 0.9)
                emission = pow2(pow2(color.g) * color.g) * 5;
            break;
        case SurfaceMaterial::Melon:
            highlightSmoothness = color.r * 0.75;
            smoothness = color.r * 0.5;
            grain = 0.66;
            break;
        case SurfaceMaterial::Hay:
            highlightSmoothness = pow2(color.r) * 0.5;
            smoothness = float(color.r > color.g * 2) * 0.3;
            break;
        case SurfaceMaterial::DriedKelp:
            polish(pow2(color.b) * 0.8, 0.5);
            break;
        case SurfaceMaterial::Sponge:
            highlightSmoothness = pow2(color.g) * 0.2;
            smoothness = highlightSmoothness * 0.5;
            break;
        case SurfaceMaterial::WetSponge:
            highlightSmoothness = color.g * 0.75;
            highlightStrength = 0.3;
            smoothness = highlightSmoothness * 0.25;
            break;
        case SurfaceMaterial::Egg:
            highlightSmoothness = (color.r + color.g) * 0.35;
            smoothness = (color.r + color.g) * 0.25;
            break;
        }
    }
};
