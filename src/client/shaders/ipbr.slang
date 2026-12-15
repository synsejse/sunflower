// Complementary Shaders' Integrated PBR+: guesses from the color of a texel, and from which block, entity or item it
// belongs to, how it reflects light and whether it glows. All numbers are from there, so are the names of the materials.
// The images of vanilla have nothing but a color. MaterialClassifier hands out the IDs.
module ipbr;
import color;
import frame;
import material_response;
import noise_texture;
import tracing;
__include ipbr_entities;

// Where the IDs of each kind of thing start, those of MaterialClassifier. Block entities have the ones below.
public static const uint FIRST_BLOCK = 10000;
static const uint FIRST_TRANSLUCENT_BLOCK = 30000;
public static const uint FIRST_ITEM = 40000;
static const uint FIRST_ENTITY = 50000;

// The same curves as Complementary Shaders', which uses them all over.
public float pow2(float x)
{
    return x * x;
}

public float3 pow2(float3 x)
{
    return x * x;
}

public float pow4(float x)
{
    return pow2(pow2(x));
}

public float pow8(float x)
{
    return pow2(pow4(x));
}

// Close to pow(x, 1.5) from 0 to 1.
public float fastPow1_5(float x)
{
    return x - x * pow2(1 - x);
}

public float3 fastPow1_5(float3 x)
{
    return x - x * pow2(1 - x);
}

// 1 - (1 - x)^n.
public float easeOut2(float x)
{
    return x * (2 - x);
}

public float3 easeOut2(float3 x)
{
    return x * (2 - x);
}

public float easeOut4(float x)
{
    return 1 - pow4(1 - x);
}

public float easeOut8(float x)
{
    return 1 - pow8(1 - x);
}

public float smooth(float x)
{
    return x * x * (3 - 2 * x);
}

float positive(float x)
{
    return max(x, 0);
}

float atMost1(float x)
{
    return min(x, 1);
}

float maxDifference(float3 color)
{
    return max3(abs(color.r - color.g), abs(color.g - color.b), abs(color.r - color.b));
}

// Whether a color is the one with these 8-bit channels.
bool isColor(float3 color, float red, float green, float blue)
{
    float3 difference = color - float3(red, green, blue) / 255;
    return dot(difference, difference) < 0.00001;
}

// The handle of a tool.
bool isStick(float3 color)
{
    return isColor(color, 40, 30, 11) || isColor(color, 73, 54, 21) || isColor(color, 104, 78, 30)
        || isColor(color, 137, 103, 39);
}

float3 rgbToHsv(float3 color)
{
    static const float4 K = float4(0, -1.0 / 3, 2.0 / 3, -1);
    float4 p = color.b <= color.g ? float4(color.gb, K.xy) : float4(color.bg, K.wz);
    float4 q = p.x <= color.r ? float4(color.r, p.yzx) : float4(p.xyw, color.r);
    float range = q.x - min(q.w, q.y);
    return float3(abs(q.z + (q.w - q.y) / (6 * range + 1e-10)), range / (q.x + 1e-10), q.x);
}

public struct IpbrMaterial
{
    // What is known of the texel.
    public uint id;
    // Gamma-encoded. Materials also change it.
    public float3 color;
    public float alpha;
    public float3 tint;
    public uint textureIndex;
    public float2 uv;
    // From -1 to 1 across the quad's part of the texture.
    public float2 fromMiddle;
    // How many texels of it lie on either side of the middle.
    public float halfTexels;
    public float3 worldPosition;
    public float3 normal;
    public float distance;
    // 1 where the view only just touches the surface, 0 from straight ahead.
    public float grazing;
    public float blockLight;
    public float skyLight;

    // What it is made of. Smoothness is 0 for matte surfaces and has nothing to do with linear roughness.
    // For the highlight of the sun and the moon, and how strong it is.
    public float highlightSmoothness = 0;
    public float highlightStrength = 1;
    // For reflections.
    public float smoothness = 0;
    // One of FRESNEL_*.
    public uint fresnel = FRESNEL_PLAIN;
    // In multiples of the color.
    public float emission = 0;
    // On top of that, gamma-encoded.
    public float3 addedGlow = 0;
    // How much of the noise against flat looking textures it gets.
    public float grain = 1;
    // How much it keeps puddles away.
    public float drainage = 0;
    // 0 for opaque surfaces. Plants let more light through.
    public float subsurface = 0;

    [mutating] public void evaluate()
    {
        if (id >= FIRST_ENTITY)
            evaluateEntity();
        else if (id >= FIRST_ITEM)
            evaluateItem();
        else if (id >= FIRST_TRANSLUCENT_BLOCK)
            evaluateTranslucentBlock();
        else if (id >= FIRST_BLOCK)
            evaluateBlock();
        else if (id != 0)
            evaluateBlockEntity();
    }

    // The same for what is drawn blended, which takes far less code.
    [mutating] public void evaluateTranslucent()
    {
        if (id >= FIRST_ENTITY)
            evaluateEntity();
        else if (id >= FIRST_TRANSLUCENT_BLOCK && id < FIRST_ITEM)
            evaluateTranslucentBlock();
    }

    // The texture without tint or mip levels, so that its colors are exact.
    float3 texel(int2 offset = 0)
    {
        uint slot = NonUniformResourceIndex(textureIndex);
        uint width, height, levels;
        textures[slot].GetDimensions(0, width, height, levels);
        int2 position = clamp(int2(uv * float2(width, height)) + offset, 0, int2(width, height) - 1);
        return textures[slot].Load(int3(position, 0)).rgb;
    }

    // From the middle of the texture to the middle of the texel, squared.
    float fromMiddleSquared()
    {
        float2 position = (floor((fromMiddle + 1) * halfTexels) + 0.5) / halfTexels - 1;
        return dot(position, position);
    }

    // Along the axis where it is farthest. 0.5 at the block's faces.
    float fromBlockCenter()
    {
        float3 position = abs(frac(worldPosition) - 0.5);
        return max3(position.x, position.y, position.z);
    }

    bool isCauldronContent()
    {
        float3 position = frac(worldPosition);
        float2 fromAxis = abs(position.xz - 0.5);
        return normal.y > 0.9 && position.y > 0.3 && max(fromAxis.x, fromAxis.y) < 0.375;
    }

    // Plants stand diagonally, the pot around them doesn't.
    bool isPottedPlant()
    {
        return abs(abs(normal.x) - 0.5) < 0.4;
    }

    [mutating] void polish(float amount)
    {
        highlightSmoothness = amount;
        smoothness = amount;
    }

    // Keeps the highlight on bright texels from standing out. `minimum` is how much it would stand out from dark ones.
    [mutating] void evenHighlights(float minimum)
    {
        highlightStrength /= lerp(minimum * 0.5 + 0.5, 1, pow4(color.r));
    }

    [mutating] void glowAsOre(float strength, float saturation = 0)
    {
        if (!frame.hasMaterials(MATERIALS_GLOWING_ORES))
            return;

        emission = strength;
        color *= pow(color, saturation);
    }

    [mutating] void redstoneOreGlow(float strength, float otherChannels)
    {
        emission = color.r * fastPow1_5(color.r) * strength;
        color.gb *= otherChannels;
    }

    [mutating] void netherPlant()
    {
        if (color.r <= 0.91)
            return;

        emission = 3 * color.g;
        color.r *= 1.2;
        addedGlow = 0.1;
    }

    [mutating] void acaciaPlanks()
    {
        polish(pow4(color.r) * 0.45);
        grain = 0.5;
    }

    [mutating] void bambooPlanks()
    {
        highlightSmoothness = color.r * 0.3;
        smoothness = color.r * 0.25;
    }

    [mutating] void birchPlanks()
    {
        polish(pow4(color.g) * 0.55);
        grain = 0.66;
    }

    [mutating] void cherryPlanks()
    {
        polish(pow4(color.g) * 0.5);
        grain = 0.66;
    }

    [mutating] void crimsonPlanks()
    {
        polish(pow2(color.r) * 0.5);
        grain = 0.77;
    }

    [mutating] void darkOakPlanks()
    {
        polish(dot(color, float3(0.2)));
        grain = 0.66;
    }

    [mutating] void junglePlanks()
    {
        polish(pow8(color.g) * 12);
        grain = 0.66;
    }

    [mutating] void mangrovePlanks()
    {
        polish(pow2(color.r) * 0.5);
    }

    [mutating] void oakPlanks()
    {
        polish(pow2(dot(color, color)) * 0.105);
        grain = 0.77;
    }

    [mutating] void paleOakPlanks()
    {
        polish(pow2(color.g) * 0.22);
        grain = 0.66;
    }

    [mutating] void sprucePlanks()
    {
        polish(pow2(dot(color, float3(0.3))));
        grain = 0.66;
    }

    [mutating] void warpedPlanks()
    {
        polish(pow2(color.g) * 0.5);
        grain = 0.77;
    }

    [mutating] void amethyst()
    {
        fresnel = FRESNEL_INTENSE;
        float factor = pow2(color.r);
        highlightSmoothness = 0.8 - factor * 0.3;
        highlightStrength = factor * 3;
        smoothness = factor;
    }

    [mutating] void anvil()
    {
        highlightSmoothness = color.r;
        smoothness = color.r;
        grain = 0.33;
    }

    [mutating] void blackstone()
    {
        highlightSmoothness = color.r;
        smoothness = color.r * 0.65;
    }

    [mutating] void candle()
    {
        color *= 1 + 0.7 * pow2(max(-fromMiddle.y + 0.6, float(normal.y > 0.9) * 1.6));
    }

    [mutating] void cobblestone()
    {
        polish(dot(color, color) * 0.17);
        highlightSmoothness = max(highlightSmoothness, 0.3 * color.g * float(color.g > color.b * 1.5));
    }

    [mutating] void copperBlock()
    {
        fresnel = FRESNEL_COPPER;
        polish(pow4(color.r) + pow2(positive(color.g - color.r * 0.5)) * 0.3);
        color *= atMost1(0.6 + 0.7 * luma(color));
        grain = 0.5;
    }

    [mutating] void copperBulb()
    {
        float3 hsvColor = rgbToHsv(color);
        if (abs(hsvColor.r - 0.09722) < 0.04305 && hsvColor.b > 0.7)
        {
            highlightSmoothness = 0.75;
            smoothness = 0.35;
            float centerGlow = pow2(positive(1 - 1.7 * pow4(fromMiddleSquared())));
            emission = pow2(blockLight) + 0.3 * color.r;
            emission *= (0.7 + 2 * pow2(centerGlow));
        }
        else if (color.r > 2.5 * (color.g + color.b))
        {
            emission = 4;
            color *= color;
        }
        else
            copperBlock();
    }

    [mutating] void coral()
    {
        float brightness = length(color);
        highlightSmoothness = brightness * 0.2;
        smoothness = brightness * 0.15;
        grain = 0.66;
    }

    [mutating] void cryingObsidian()
    {
        obsidian();
        highlightStrength *= 0.5;
        float factor0 = easeOut4(positive(color.b - color.g * 6));
        float factor1 = pow2(color.b);
        emission = 1.35 + pow4(factor1) * 7.5;
        emission *= factor0;
        color.r *= 1.15;
        addedGlow = factor0 * min(positive(factor1 * 0.7 - 0.1) * 1.3, 0.5);
    }

    [mutating] void deepslate()
    {
        polish(pow(color.g, 1.5) * 0.55);
        fresnel = FRESNEL_INTENSE;
    }

    [mutating] void diamondBlock()
    {
        fresnel = FRESNEL_INTENSE;
        float factor = max(color.g, 0.8);
        float factor2 = pow2(factor);
        float factor4 = pow2(factor2);
        highlightSmoothness = factor - pow4(color.g) * 0.4;
        highlightStrength = 3 * max(pow2(factor4), 0.2);
        smoothness = factor4 * 0.75;
        color *= 0.7 + 0.4 * luma(color);
        grain = 0.5;
    }

    [mutating] void dirt()
    {
        highlightSmoothness = color.r * 0.1 + 0.1;
    }

    [mutating] void emeraldBlock()
    {
        fresnel = FRESNEL_INTENSE;
        float factor = pow2(easeOut4(luma(color)));
        float factor2 = pow2(factor);
        float factor4 = pow2(factor2);
        highlightSmoothness = factor - factor4 * 0.4;
        highlightStrength = 3 * factor4;
        smoothness = factor4 * 0.75;
        grain = 0.5;
    }

    [mutating] void endPortalFrame()
    {
        highlightSmoothness = 0.25;
        smoothness = 0.45;
    }

    [mutating] void endStone()
    {
        float factor = pow4(color.r);
        highlightSmoothness = factor * 0.65;
        smoothness = highlightSmoothness * 0.6;
        grain = 0.66;
    }

    [mutating] void froglights(float power)
    {
        emission = (0.6 + pow(dot(color, color) * 0.33, power)) * 1.7;
        color = pow2(color);
    }

    [mutating] void goldBlock()
    {
        fresnel = FRESNEL_GOLD;
        float colorG2 = pow2(color.g);
        float colorG4 = pow2(colorG2);
        float factor = max(color.g, 0.8);
        highlightSmoothness = atMost1(factor - colorG4 * 0.5);
        highlightStrength = 3.5 * max(colorG4, 0.2);
        smoothness = colorG4;
        color *= 0.5 + 0.4 * luma(color);
        grain = 0.33;
    }

    [mutating] void ironBlock()
    {
        highlightSmoothness = pow4(color.r);
        highlightStrength = highlightSmoothness * 3;
        smoothness = highlightSmoothness;
        fresnel = FRESNEL_INTENSE;
        color *= 0.6 + 0.5 * luma(color);
        grain = 0.33;
    }

    [mutating] void lanternMetal()
    {
        highlightSmoothness = color.b;
        smoothness = color.b;
        grain = 0.66;
    }

    [mutating] void lapisBlock()
    {
        polish(pow2(color.b) * 0.8);
        grain = 0.5;
    }

    [mutating] void lava()
    {
        color *= 0.84;
        emission = luma(color) * 7.48 + 0.5;
        addedGlow = clamp(pow8(smooth(emission * 0.28)), 0.12, 0.4) * 1.3 * float3(0.25, 0.175, 0.175);
        drainage = 1;
    }

    [mutating] void leaves()
    {
        subsurface = 2;
        float factor = atMost1(pow2(color.g - 0.15 * (color.r + color.b)) * 2.5);
        highlightSmoothness = factor * 0.4;
        highlightStrength = factor * 4 + 2;
        highlightStrength *= 1 - pow4(grazing);
    }

    [mutating] void netheriteBlock()
    {
        highlightSmoothness = atMost1(pow2(color.r * 2));
        highlightStrength = highlightSmoothness * 2;
        smoothness = highlightSmoothness;
        grain = 0.33;
    }

    [mutating] void netherrack()
    {
        polish(pow2(color.r) * 1.5);
    }

    [mutating] void oakWood()
    {
        polish(pow4(color.g) * 2.5);
    }

    [mutating] void obsidian()
    {
        fresnel = FRESNEL_INTENSE;
        float factor = positive(0.3 - abs(color.r - 0.3)) * 1.5;
        highlightSmoothness = factor;
        highlightStrength = 2 + atMost1(highlightSmoothness * 2) * 1.5;
        highlightSmoothness = atMost1(highlightSmoothness);
        smoothness = atMost1(factor + 0.07);
        grain = 1.25;
    }

    [mutating] void openEyeblossom()
    {
        subsurface = 1;
        color *= 0.97 - 0.2 * fromMiddle.x;
        if (color.r > 0.7 && color.r > color.g * 1.2 && color.g > color.b * 2)
        {
            emission = 5 * color.g;
            color *= color;
        }
    }

    [mutating] void paleOakWood()
    {
        smoothness = pow2(color.g) * 0.7;
        highlightSmoothness = smoothness;
    }

    [mutating] void pumpkin()
    {
        highlightSmoothness = color.g * 0.25;
    }

    [mutating] void quartzBlock()
    {
        fresnel = FRESNEL_INTENSE;
        float factor = color.g;
        float factor2 = pow2(factor);
        float factor4 = pow2(factor2);
        float factor8 = pow2(factor4);
        highlightSmoothness = factor - factor8 * 0.5;
        highlightStrength = 3.5 * factor8;
        smoothness = factor8;
        evenHighlights(0.5);
        grain = 0.5;
    }

    [mutating] void rawCopperBlock()
    {
        fresnel = FRESNEL_COPPER;
        highlightSmoothness = atMost1(pow2(color.r + color.g * 0.25) * 0.4);
        smoothness = atMost1(highlightSmoothness * highlightSmoothness * 2);
    }

    [mutating] void rawGoldBlock()
    {
        fresnel = FRESNEL_GOLD;
        highlightSmoothness = pow4(color.g);
        smoothness = 0.5 * (highlightSmoothness + color.b);
    }

    [mutating] void rawIronBlock()
    {
        fresnel = FRESNEL_INTENSE;
        highlightSmoothness = pow4(color.r) * 0.7;
        smoothness = highlightSmoothness * 0.6;
    }

    [mutating] void redstoneBlock()
    {
        fresnel = FRESNEL_REDSTONE;
        float factor = pow2(color.r);
        highlightSmoothness = 0.4;
        highlightStrength = factor + 0.2;
        smoothness = factor * 0.5 + 0.1;
        grain = 0.77;
    }

    [mutating] void redstoneTorch()
    {
        if (color.r > 0.65 && abs(color.g - color.b) < 0.1)
        {
            emission = (3.5 - 2.25 * color.g) * 0.97;
            color *= color;
            color.gb = max(color.gb * float2(0.75, 0.5), color.gb * color.gb);
        }
        else if (color.r > color.g * 2)
        {
            fresnel = FRESNEL_REDSTONE;
            float factor = pow2(color.r);
            highlightSmoothness = 0.4;
            highlightStrength = factor + 0.4;
            smoothness = factor * 0.7 + 0.3;
        }
    }

    [mutating] void snow()
    {
        highlightSmoothness = (1 - pow(color.g, 64) * 0.3) * 0.4;
        highlightStrength = 2;
        smoothness = highlightSmoothness;
        evenHighlights(0.5);
        drainage = 1;
    }

    [mutating] void stone()
    {
        polish(pow4(color.g) * 2);
        grain = 0.77;
    }

    [mutating] void torchflower()
    {
        subsurface = 1;
        color *= 0.97 - 0.2 * fromMiddle.x;
        if (color.r + color.g > color.b + 1.1)
            emission = 0.8;
        else if (color.r > color.g + color.b)
            emission = 0.2;
    }

    // In ranges, because drivers turn a switch into one long chain of comparisons. Four IDs at a time share a material,
    // except for what only Complementary Shaders itself has a use for.
    [mutating] void evaluateBlock()
    {
        if (id < 10512)
        {
            if (id < 10256)
            {
                if (id < 10128)
                    evaluate10000();
                else
                    evaluate10128();
            }
            else
            {
                if (id < 10384)
                    evaluate10256();
                else
                    evaluate10384();
            }
        }
        else
        {
            if (id < 10768)
            {
                if (id < 10640)
                    evaluate10512();
                else
                    evaluate10640();
            }
            else
            {
                if (id < 10896)
                    evaluate10768();
                else
                    evaluate10896();
            }
        }
    }

    [mutating] void evaluate10000()
    {
        switch (id & ~3u)
        {
        // Grounded Waving Foliage.
        case 10004:
        // Upper Waving Foliage.
        case 10020:
            subsurface = 1;
            color *= 0.97 - 0.2 * fromMiddle.x;
            break;
        // Leaves.
        case 10008:
            leaves();
            break;
        // Non-waving Foliage.
        case 10016:
            subsurface = 1;
            break;
        // Modded Light Sources.
        case 10028:
            emission = luma(color) * 2.5;
            break;
        // Stone Bricks.
        case 10032:
            stone();
            grain = 0.66;
            break;
        // Anvil.
        case 10036:
        // Empty Cauldron, Hopper.
        case 10044:
            anvil();
            break;
        // Rails.
        case 10040:
        {
            color = texel();
            if (color.r > 0.1 && color.g + color.b < 0.1)
            {
                if (color.r > 0.5)
                {
                    color *= color;
                    emission = 8 * color.r;
                }
                else if (color.r > color.g * 2)
                {
                    fresnel = FRESNEL_REDSTONE;
                    float factor = pow2(color.r);
                    highlightSmoothness = 0.4;
                    highlightStrength = factor + 0.4;
                    smoothness = factor * 0.7 + 0.3;
                }
            }
            else if (abs(color.r - color.b) < 0.15)
                ironBlock();
            else if (color.g > color.b * 2)
                goldBlock();
            else
                oakPlanks();
            break;
        }
        // Water Cauldron.
        case 10048:
            if (isCauldronContent())
            {
                highlightSmoothness = 0.3;
                smoothness = 1;
                fresnel = FRESNEL_INTENSE;
                grain = 0;
            }
            else
                anvil();
            break;
        // Powder Snow Cauldron.
        case 10052:
            if (isCauldronContent())
                snow();
            else
                anvil();
            break;
        // Lava Cauldron.
        case 10056:
            if (isCauldronContent())
                lava();
            else
                anvil();
            break;
        // Lever.
        case 10060:
            if (color.r * 0.5 > color.g + color.b)
            {
                color *= color;
                emission = 4;
            }
            else
                cobblestone();
            break;
        // Lectern.
        case 10064:
            oakPlanks();
            break;
        // Lava.
        case 10068:
            lava();
            break;
        // Fire.
        case 10072:
            emission = 2.35;
            color *= easeOut2(luma(color));
            break;
        // Soul Fire.
        case 10076:
            emission = 1.5;
            color = fastPow1_5(color);
            break;
        // Stone, Coal Ore, Smooth Stone, Grindstone, Stonecutter.
        case 10080:
            stone();
            break;
        // Granite.
        case 10084:
            polish(pow4(color.r) * 0.75);
            break;
        // Diorite.
        case 10088:
            polish(pow4(color.g) * 0.5);
            evenHighlights(0.75);
            break;
        // Andesite.
        case 10092:
            polish(pow4(color.g) * 1.3);
            break;
        // Polished Granite.
        case 10096:
            polish(0.1 + color.r * 0.4);
            grain = 0.77;
            break;
        // Polished Diorite.
        case 10100:
            polish(pow2(color.g) * 0.7);
            evenHighlights(0.75);
            grain = 0.77;
            break;
        // Polished Andesite, Packed Mud, Mud Bricks, Bricks.
        case 10104:
            polish(pow2(color.g));
            grain = 0.77;
            break;
        // Deepslate: Non-polished Variants, Deepslate Coal Ore.
        case 10108:
            deepslate();
            break;
        // Deepslate: Polished Variants, Mud, Mangrove Roots, Muddy Mangrove Roots.
        case 10112:
            deepslate();
            grain = 0.77;
            break;
        // Calcite.
        case 10116:
            highlightStrength = pow2(color.g) + 1;
            polish(1 - color.g * 0.5);
            evenHighlights(0.75);
            break;
        // Dripstone, Daylight Detector.
        case 10120:
            polish(pow2(luma(color)) * 0.9 + 0.1);
            grain = 0.66;
            break;
        // Snowy Variants of Grass Block, Podzol, Mycelium.
        case 10124:
        {
            float dotColor = dot(color, color);
            if (dotColor > 1.5)
                snow();
            else
                dirt();
            break;
        }
        }
    }

    [mutating] void evaluate10128()
    {
        switch (id & ~3u)
        {
        // Dirt, Coarse Dirt, Rooted Dirt, Podzol: Normal, Mycelium: Normal, Farmland: Dry.
        case 10128:
            dirt();
            break;
        // Grass Block: Normal.
        case 10132:
            if (tint.b < 0.98)
                highlightSmoothness = pow2(color.g);
            else
                dirt();
            break;
        // Farmland: Wet.
        case 10136:
            if (normal.y > 0.99)
            {
                highlightSmoothness = clamp(pow4(1 - color.r) * 2.5, 0.5, 1);
                highlightStrength = 0.5 + pow2(highlightSmoothness);
                smoothness = pow2(highlightSmoothness) * 0.5;
            }
            else
                dirt();
            break;
        // Netherrack.
        case 10140:
            netherrack();
            break;
        // Warped Nylium, Warped Wart Block.
        case 10144:
            if (color.g == color.b && color.g > 0.0001)
                netherrack();
            else
            {
                polish(color.g * 0.5);
                grain = 0.77;
            }
            break;
        // Crimson Nylium, Nether Wart Block.
        case 10148:
            if (color.g == color.b && color.g > 0.0001 && color.r < 0.522)
                netherrack();
            else
            {
                polish(color.r * 0.5);
                grain = 0.77;
            }
            break;
        // Cobblestone, Mossy Cobblestone, Furnace: Unlit, Smoker: Unlit, Blast Furnace: Unlit, Lodestone, Piston,
        // Sticky Piston, Dispenser, Dropper.
        case 10152:
            cobblestone();
            break;
        // Oak Planks: Clean Variants, Bookshelf, Crafting Table, Tripwire Hook, Poplar Planks: Clean Variants.
        case 10156:
            oakPlanks();
            break;
        // Oak Log, Oak Wood, Poplar Log, Poplar Wood.
        case 10160:
            if (color.g > 0.48 || color.b > 0.25 ||
                isColor(color, 126, 98, 55) ||
                isColor(color, 150, 116, 65))
                oakPlanks();
            else
                oakWood();
            break;
        // Spruce Planks: Clean Variants.
        case 10164:
            sprucePlanks();
            break;
        // Spruce Log, Spruce Wood.
        case 10168:
            if (color.g > 0.25)
                sprucePlanks();
            else
                polish(pow2(color.g) * 2.5);
            break;
        // Birch Planks: Clean Variants, Scaffolding, Loom.
        case 10172:
            birchPlanks();
            break;
        // Birch Log, Birch Wood.
        case 10176:
            if (color.r - color.b > 0.15)
                birchPlanks();
            else
            {
                polish(pow2(color.g) * 0.25);
                grain = 1.25;
            }
            break;
        // Jungle Planks: Clean Variants, Composter.
        case 10180:
            junglePlanks();
            break;
        // Jungle Log, Jungle Wood.
        case 10184:
            if (color.g > 0.405)
                junglePlanks();
            else
            {
                polish(pow4(color.g) * 5);
                grain = 0.77;
            }
            break;
        // Acacia Planks: Clean Variants.
        case 10188:
            acaciaPlanks();
            break;
        // Acacia Log, Acacia Wood.
        case 10192:
            if (color.r - color.b > 0.2)
                acaciaPlanks();
            else
            {
                polish(pow2(color.b) * 1.3);
                grain = 0.66;
            }
            break;
        // Dark Oak Planks: Clean Variants.
        case 10196:
            darkOakPlanks();
            break;
        // Dark Oak Log, Dark Oak Wood.
        case 10200:
            if (color.r - color.g > 0.08 ||
                isColor(color, 48, 30, 14))
                darkOakPlanks();
            else
                polish(color.r * 0.4);
            break;
        // Mangrove Planks: Clean Variants.
        case 10204:
            mangrovePlanks();
            break;
        // Mangrove Log, Mangrove Wood.
        case 10208:
            if (color.r - color.g > 0.2)
                mangrovePlanks();
            else
                polish(pow2(color.r) * 0.6);
            break;
        // Crimson Planks: Clean Variants.
        case 10212:
            crimsonPlanks();
            break;
        // Crimson Stem, Crimson Hyphae.
        case 10216:
            if (color.r / color.b > 2.5)
            {
                emission = pow2(color.r) * 6.5;
                color.gb *= 0.5;
            }
            else
                crimsonPlanks();
            break;
        // Warped Planks: Clean Variants.
        case 10220:
            warpedPlanks();
            break;
        // Warped Stem, Warped Hyphae.
        case 10224:
            if (color.r < 0.37 * color.b || color.r + color.g * 3 < 3.4 * color.b)
                emission = pow2(color.g + 0.2 * color.b) * 4.5 + 0.15;
            else
                warpedPlanks();
            break;
        // Bedrock.
        case 10228:
            polish(color.b * 0.2 + 0.1);
            grain = 1.5;
            break;
        // Sand, Suspicious Sand.
        case 10232:
            polish(pow(color.g, 16) * 2);
            highlightStrength = 2;
            evenHighlights(0.5);
            smoothness *= positive(skyLight - 0.95) * 20;
            drainage = 1;
            break;
        // Red Sand.
        case 10236:
            polish(pow(color.r, 10));
            highlightStrength = 2;
            grain = 0.77;
            drainage = 1;
            break;
        // Sandstone.
        case 10240:
            highlightStrength = 2;
            polish(pow4(color.g) * 0.5);
            evenHighlights(0.5);
            grain = 0.77;
            break;
        // Red Sandstone.
        case 10244:
            highlightStrength = 2;
            polish(pow4(color.r) * 0.35);
            grain = 0.5;
            break;
        // Netherite Block.
        case 10248:
            netheriteBlock();
            break;
        // Ancient Debris.
        case 10252:
            polish(pow2(color.r));
            grain = 1.5;
            glowAsOre(1.5 + 0.6 * min(pow2(color.g * 6), 8), 0.75);
            break;
        }
    }

    [mutating] void evaluate10256()
    {
        switch (id & ~3u)
        {
        // Iron Bars.
        case 10256:
            ironBlock();
            break;
        // Iron Block, Heavy Weighted Pressure Plate.
        case 10264:
            ironBlock();
            color *= max(color.r, 0.85) * 0.9;
            break;
        // Raw Iron Block.
        case 10268:
            rawIronBlock();
            break;
        // Iron Ore.
        case 10272:
            if (color.r != color.g)
            {
                rawIronBlock();
                if (color.r - color.b > 0.15)
                    glowAsOre(fastPow1_5(color.r) * 1.5, 0.5);
            }
            else
                stone();
            break;
        // Deepslate Iron Ore.
        case 10276:
            if (color.r != color.g)
            {
                rawIronBlock();
                if (color.r - color.b > 0.15)
                    glowAsOre(fastPow1_5(color.r) * 1.5, 0.5);
            }
            else
                deepslate();
            break;
        // Raw Copper Block.
        case 10280:
            rawCopperBlock();
            break;
        // Copper Ore.
        case 10284:
            if (color.r != color.g)
            {
                rawCopperBlock();
                if (max(color.r * 0.5, color.g) - color.b > 0.05
                    && (color.r + color.g > 1.9 || color.r + color.g + color.b < 1.9))
                    glowAsOre(color.r * 2 + 0.7, 1);
            }
            else
                stone();
            break;
        // Deepslate Copper Ore.
        case 10288:
            if (color.r != color.g)
            {
                rawCopperBlock();
                if (max(color.r * 0.5, color.g) - color.b > 0.05)
                    glowAsOre(color.r * 2 + 0.7, 1);
            }
            else
                deepslate();
            break;
        // Copper Block: All Non-raw Variants.
        case 10292:
            copperBlock();
            break;
        // Raw Gold Block.
        case 10296:
            rawGoldBlock();
            break;
        // Gold Ore.
        case 10300:
            if ((color.g - color.b > 0.15 || color.r > 0.99)
                && (color.r + color.g > 1.9 || color.r + color.g + color.b < 1.9))
            {
                rawGoldBlock();
                if (color.g - color.b > 0.15 || color.r > 0.99)
                    glowAsOre(color.r + 1, 1);
            }
            else
                stone();
            break;
        // Deepslate Gold Ore.
        case 10304:
            if (color.r != color.g || color.r > 0.99)
            {
                rawGoldBlock();
                if (color.g - color.b > 0.15 || color.r > 0.99)
                    glowAsOre(color.r + 1, 1);
            }
            else
                deepslate();
            break;
        // Nether Gold Ore.
        case 10308:
            if (color.g != color.b)
            {
                rawGoldBlock();
                glowAsOre(color.g * 1.5);
            }
            else
                netherrack();
            break;
        // Gold Block, Light Weighted Pressure Plate.
        case 10312:
            goldBlock();
            break;
        // Diamond Block.
        case 10316:
            diamondBlock();
            break;
        // Diamond Ore.
        case 10320:
            if (color.b / color.r > 1.5 || color.b > 0.8)
            {
                diamondBlock();
                glowAsOre(color.g + 1.5, 1);
            }
            else
                stone();
            break;
        // Deepslate Diamond Ore.
        case 10324:
            if (color.b / color.r > 1.5 || color.b > 0.8)
            {
                diamondBlock();
                glowAsOre(color.g + 1.5, 1);
            }
            else
                deepslate();
            break;
        // Amethyst Block, Budding Amethyst.
        case 10328:
            amethyst();
            color *= 0.7 + 0.3 * luma(color);
            grain = 0.66;
            break;
        // Amethyst Cluster, Amethyst Buds.
        case 10332:
            amethyst();
            grain = 0.66;
            if (!frame.hasMaterials(MATERIALS_GLOWING_ORES))
                break;
            emission = pow2(positive(1 - fromBlockCenter() * 1.85) * color.g) * 7;
            if (isColor(color, 254, 203, 230))
                emission = pow(emission, positive(1 - 0.2 * positive(emission - 1)));
            color.g *= 1 - emission * 0.07;
            emission *= 1.3;
            break;
        // Emerald Block.
        case 10336:
            emeraldBlock();
            break;
        // Emerald Ore.
        case 10340:
        {
            float dif = maxDifference(color);
            if (dif > 0.4 || color.b > 0.85)
            {
                emeraldBlock();
                glowAsOre(2, 1);
            }
            else
                stone();
            break;
        }
        // Deepslate Emerald Ore.
        case 10344:
        {
            float dif = maxDifference(color);
            if (dif > 0.4 || color.b > 0.85)
            {
                emeraldBlock();
                glowAsOre(2, 1);
            }
            else
                deepslate();
            break;
        }
        // Azalea, Flowering Azalea.
        case 10348:
            cobblestone();
            break;
        // Lapis Block.
        case 10352:
            lapisBlock();
            break;
        // Lapis Ore.
        case 10356:
            if (color.r != color.g)
            {
                lapisBlock();
                highlightSmoothness *= 0.5;
                smoothness *= 0.5;
                if (color.b - color.r > 0.2)
                    glowAsOre(2, 1);
            }
            else
                stone();
            break;
        // Deepslate Lapis Ore.
        case 10360:
            if (color.r != color.g)
            {
                lapisBlock();
                highlightSmoothness *= 0.5;
                smoothness *= 0.5;
                if (color.b - color.r > 0.2)
                    glowAsOre(2, 1);
            }
            else
                deepslate();
            break;
        // Quartz Block.
        case 10364:
            quartzBlock();
            break;
        // Nether Quartz Ore.
        case 10368:
            if (color.g != color.b)
            {
                quartzBlock();
                glowAsOre(pow2(color.b * 1.6));
            }
            else
                netherrack();
            break;
        // Obsidian.
        case 10372:
            obsidian();
            break;
        // Purpur Block.
        case 10376:
            highlightStrength = 2;
            polish(pow2(color.r) * 0.6);
            grain = 0.5;
            break;
        // 8 Layer Snow, Snow Block, Powder Snow.
        case 10380:
            snow();
            break;
        }
    }

    [mutating] void evaluate10384()
    {
        switch (id & ~3u)
        {
        // Packed Ice.
        case 10384:
        {
            fresnel = FRESNEL_INTENSE;
            float factor = pow2(color.g);
            float factor2 = pow2(factor);
            highlightSmoothness = 1 - 0.5 * factor;
            highlightStrength = factor2 * 3.5;
            smoothness = factor;
            grain = 0.33;
            break;
        }
        // Blue Ice.
        case 10388:
        {
            fresnel = FRESNEL_INTENSE;
            float factor = atMost1(pow2(color.g) * 1.38);
            float factor2 = pow2(factor);
            highlightSmoothness = 1 - 0.5 * factor;
            highlightStrength = factor2 * 3.5;
            smoothness = fastPow1_5(color.g);
            grain = 0.33;
            break;
        }
        // Pumpkin, Carved Pumpkin.
        case 10392:
            pumpkin();
            break;
        // Jack o'Lantern.
        case 10396:
        {
            pumpkin();
            if (color.b > 0.28 && color.r > 0.9)
            {
                float factor = pow2(color.g);
                emission = pow2(factor) * factor * 5;
            }
            break;
        }
        // Sea Pickle: Waterlogged.
        case 10404:
            if (color.b > 0.5)
            {
                color.g *= 1.1;
                emission = 5;
            }
            break;
        // Basalt.
        case 10408:
            polish(color.r * 0.45);
            grain = 0.77;
            break;
        // Glowstone.
        case 10412:
            emission = positive(color.g - 0.3) * 4.6;
            color.rg += emission * float2(0.15, 0.05);
            break;
        // Nether Bricks.
        case 10416:
        {
            float factor = smooth(atMost1(color.r * 1.5));
            factor = factor > 0.12 ? factor : factor * 0.5;
            highlightSmoothness = factor;
            smoothness = factor;
            break;
        }
        // Red Nether Bricks.
        case 10420:
        {
            float factor = color.r * 0.9;
            factor = color.r > 0.215 ? factor : factor * 0.25;
            highlightSmoothness = factor;
            smoothness = factor;
            grain = 0.77;
            break;
        }
        // Melon.
        case 10424:
            highlightSmoothness = color.r * 0.75;
            smoothness = color.r * 0.5;
            grain = 0.66;
            break;
        // End Stone.
        case 10428:
            endStone();
            break;
        // Terracotta.
        case 10432:
            highlightSmoothness = 0.25;
            highlightStrength = 1.5;
            smoothness = 0.17;
            grain = 0.33;
            break;
        // Glazed Terracotta.
        case 10436:
            highlightSmoothness = 0.75;
            smoothness = 0.35;
            grain = 0.5;
            break;
        // Prismarine, Prismarine Bricks.
        case 10440:
            highlightSmoothness = pow2(color.g) * 0.8;
            highlightStrength = 1.5;
            smoothness = highlightSmoothness;
            grain = 0.66;
            break;
        // Dark Prismarine.
        case 10444:
            highlightSmoothness = atMost1(pow2(color.g) * 2);
            highlightStrength = 1.5;
            smoothness = highlightSmoothness;
            grain = 0.77;
            break;
        // Sea Lantern.
        case 10448:
        {
            smoothness = atMost1(positive(0.5 - color.r) * 2);
            highlightSmoothness = color.g;
            float factor = pow2(positive(1 - 1.7 * pow4(fromMiddleSquared())));
            emission = pow2(color.b) * 1.6 + 2.2 * factor;
            emission *= 0.4 + positive(0.6 - 0.006 * distance);
            color.rb *= float2(1.13, 1.1);
            grain = 0.5;
            break;
        }
        // Magma Block.
        case 10452:
            if (color.g > 0.22)
            {
                emission = pow4(color.r) * 4;
                drainage = color.g * 4;
                color.gb *= max(2 - 11 * pow2(color.g), 0.5);
                addedGlow = emission * 0.075;
            }
            else
            {
                netherrack();
                emission = 0.2;
            }
            break;
        // Command Block.
        case 10456:
        {
            color = texel();
            float2 absCoord = abs(fromMiddle);
            float maxCoord = max(absCoord.x, absCoord.y);
            float dif = maxDifference(color);
            if (dif > 0.1 && maxCoord < 0.375 &&
                !isColor(color, 111, 73, 43) &&
                !isColor(color, 207, 166, 139) &&
                !isColor(color, 155, 139, 207) &&
                !isColor(color, 161, 195, 180) &&
                !isColor(color, 201, 143, 107) &&
                !isColor(color, 135, 121, 181) &&
                !isColor(color, 131, 181, 145))
            {
                emission = 6;
                color *= color;
                highlightStrength = 2;
                addedGlow = 0.5;
            }
            else
                polish(dot(color, color) * 0.33);
            break;
        }
        // Concrete except Lime.
        case 10460:
            highlightSmoothness = 0.4;
            highlightStrength = 1.5;
            smoothness = 0.3;
            grain = 0.2;
            break;
        // Concrete Powder.
        case 10464:
            highlightSmoothness = 0.2;
            smoothness = 0.1;
            grain = 0.5;
            break;
        // Coral Block.
        case 10468:
        // Coral Fan, Coral.
        case 10472:
            coral();
            break;
        // Crying Obsidian.
        case 10476:
            cryingObsidian();
            break;
        // Blackstone.
        case 10480:
            blackstone();
            break;
        // Gilded Blackstone.
        case 10484:
            if (color.r > color.b * 3)
            {
                rawGoldBlock();
                glowAsOre(color.g * 1.5);
            }
            else
                blackstone();
            break;
        // Lily Pad.
        case 10488:
        {
            subsurface = 2;
            float factor = atMost1(color.g * 2);
            highlightSmoothness = factor * 0.5;
            highlightStrength = factor;
            break;
        }
        // Dirt Path.
        case 10492:
            dirt();
            break;
        // Torch.
        case 10496:
            if (color.r > 0.95)
            {
                emission = luma(color);
                emission *= 3.5;
                color.r *= 1.3;
                color.b *= 0.5;
            }
            break;
        // End Rod.
        case 10500:
        {
            float dotColor = dot(color, color);
            if (dotColor > 2)
            {
                emission = 3.3;
                emission *= 0.4 + positive(0.6 - 0.006 * distance);
                color = pow2(color);
                color.g *= 0.95;
            }
            else if (fromBlockCenter() < 0.4376)
                color *= 1.8;
            break;
        }
        // Chorus Flower: Alive.
        case 10508:
        {
            float dotColor = dot(color, color);
            if (dotColor > 1)
                emission = pow8(dotColor * 0.33) + 0.2 * dotColor;
            break;
        }
        }
    }

    [mutating] void evaluate10512()
    {
        switch (id & ~3u)
        {
        // Chorus Flower: Dead.
        case 10512:
        {
            float3 checkColor = texel();
            if (isColor(checkColor, 164, 157, 126) ||
                isColor(checkColor, 201, 197, 176) ||
                isColor(checkColor, 226, 221, 188) ||
                isColor(checkColor, 153, 142, 95))
            {
                emission = min(luma(color), 0.75) / 0.75;
                emission = pow4(emission) * 6.5;
                color.gb *= 0.85;
            }
            else
                emission = positive(luma(color) - 0.5) * 3;
            break;
        }
        // Furnace: Lit.
        case 10516:
        {
            cobblestone();
            float dotColor = dot(color, color);
            emission = 2.5 * dotColor * positive(pow8(color.r) - color.b) + pow(dotColor * 0.35, 32);
            color.r *= 1 + 0.1 * emission;
            break;
        }
        // Cactus.
        case 10520:
        {
            float factor = easeOut2(color.r);
            highlightSmoothness = factor * 0.5;
            highlightStrength = factor;
            break;
        }
        // Note Block, Jukebox.
        case 10524:
        {
            float factor = color.r * 0.5;
            highlightSmoothness = factor;
            smoothness = factor;
            grain = 0.66;
            break;
        }
        // Soul Torch.
        case 10528:
            if (color.b > 0.6)
            {
                emission = 2.7;
                color = fastPow1_5(color);
                color.r = atMost1(color.r + 0.1);
            }
            break;
        // Brown Mushroom Block.
        case 10532:
        {
            if (color.r > color.g && color.g > color.b && color.b > 0.37)
                cobblestone();
            else
            {
                float factor = pow2(color.r) * color.r * 0.8;
                highlightStrength = 1.5;
                highlightSmoothness = factor;
                smoothness = factor * 0.9;
                grain = 0.33;
            }
            break;
        }
        // Red Mushroom Block.
        case 10536:
        {
            if (color.r > color.g && color.g > color.b && color.b > 0.37)
                cobblestone();
            else
            {
                float factor = atMost1(pow2(color.g) + 0.25);
                highlightStrength = 1.5;
                highlightSmoothness = factor;
                smoothness = factor * 0.7;
                grain = 0.33;
            }
            break;
        }
        // Mushroom Stem.
        case 10540:
        {
            if (color.r > color.g && color.g > color.b && color.b < 0.6)
                cobblestone();
            else
            {
                float factor = pow4(color.g);
                highlightStrength = 1.5;
                highlightSmoothness = factor;
                smoothness = factor * 0.5;
                grain = 0.33;
            }
            break;
        }
        // Glow Lichen.
        case 10544:
        {
            if (!frame.hasMaterials(MATERIALS_GLOWING_ORES))
                break;
            float dotColor = dot(color, color);
            emission = min(pow2(pow2(dotColor) * dotColor) * 1.4 + dotColor * 0.9, 6);
            emission = lerp(emission, dotColor * 1.5, atMost1(distance / 96));
            float lichenSkyLightFactor = pow2(1 - atMost1(skyLight * 2.9));
            emission *= lichenSkyLightFactor;
            color.r *= 1 + 0.15 * lichenSkyLightFactor;
            break;
        }
        // Enchanting Table: Base.
        case 10548:
        {
            float dotColor = dot(color, color);
            if (dotColor < 0.19 && color.r < color.b)
                obsidian();
            else if (color.g >= color.r)
                diamondBlock();
            else
                highlightSmoothness = color.r * 0.3 + 0.1;
            break;
        }
        // End Portal Frame: Inactive.
        case 10552:
            if (abs(color.r - color.g - 0.05) < 0.10)
                endStone();
            else
                endPortalFrame();
            break;
        // End Portal Frame: Active.
        case 10556:
        {
            if (abs(color.r - color.g - 0.05) < 0.10)
                endStone();
            else
            {
                endPortalFrame();
                float2 absCoord = abs(frac(worldPosition.xz) - 0.5);
                float maxCoord = max(absCoord.x, absCoord.y);
                if (maxCoord < 0.2505)
                {
                    highlightSmoothness = 0.5;
                    smoothness = 0.5;
                    emission = pow2(min(color.g, 0.25)) * 170 * (0.28 - maxCoord);
                }
                else
                {
                    float minCoord = min(absCoord.x, absCoord.y);
                    if (isColor(color, 153, 198, 147) && minCoord > 0.25)
                    {
                        emission = 1.4;
                        color = float3(0.45, 1, 0.6);
                    }
                }
            }
            break;
        }
        // Lantern.
        case 10560:
            lanternMetal();
            emission = 4.3 * positive(color.r - color.b);
            emission += min(pow4(0.75 * dot(color, color)), 5);
            color.gb *= pow(float2(0.8, 0.7), sqrt(emission) * 0.5);
            break;
        // Soul Lantern.
        case 10564:
            lanternMetal();
            emission = 1.45 * positive(color.g - color.r * 2);
            emission += 1.17 * min(pow4(0.55 * dot(color, color)), 3.5);
            break;
        // Turtle Egg, Sniffer Egg.
        case 10568:
            highlightSmoothness = (color.r + color.g) * 0.35;
            smoothness = (color.r + color.g) * 0.25;
            break;
        // Dragon Egg.
        case 10572:
            emission = float(color.b > 0.1) * 10 + 1.25;
            break;
        // Smoker: Lit.
        case 10576:
        {
            float dotColor = dot(color, color);
            if (color.r > color.b * 2 && dotColor > 0.7)
            {
                emission = 2.5 * dotColor;
                color.r *= 1.5;
            }
            else
                cobblestone();
            break;
        }
        // Blast Furnace: Lit.
        case 10580:
        {
            float dotColor = dot(color, color);
            if (color.r > color.b * 2 && dotColor > 0.7)
            {
                emission = pow2(color.g) * (20 - 13.7 * float(color.b > 0.25));
                color.r *= 1.5;
            }
            else
                cobblestone();
            break;
        }
        // Coal Block.
        case 10584:
            polish(dot(color, float3(0.5)));
            break;
        // Respawn Anchor: Unlit.
        case 10588:
            cryingObsidian();
            emission += 0.2;
            break;
        // Respawn Anchor: Lit.
        case 10592:
        {
            cryingObsidian();
            float2 absCoord = abs(fromMiddle);
            if (normal.y > 0.9 && max(absCoord.x, absCoord.y) < 0.754)
            {
                highlightStrength = 0;
                smoothness = 0;
                emission = pow2(color.r) * color.r * 16;
                addedGlow = 0;
            }
            else if (color.r + color.g > 1.3)
                emission = 4.5 * easeOut8(positive(color.r + color.g - 1.3));
            emission += 0.3;
            break;
        }
        // Redstone Wire: Lit.
        case 10596:
        {
            redstoneBlock();
            float3 colorP = color / tint;
            emission = pow2((colorP.r + color.r) * 0.5) * 3.5;
            color.gb *= 0.25;
            break;
        }
        // Redstone Wire: Unlit.
        case 10600:
        // Redstone Block.
        case 10608:
            redstoneBlock();
            break;
        // Redstone Torch.
        case 10604:
            redstoneTorch();
            break;
        // Redstone Ore: Unlit.
        case 10612:
            if (color.r - color.g > 0.2)
            {
                redstoneBlock();
                if (frame.hasMaterials(MATERIALS_GLOWING_ORES))
                    redstoneOreGlow(4, 0.1);
            }
            else
                stone();
            break;
        // Redstone Ore: Lit.
        case 10616:
            if (color.r - color.g > 0.2)
            {
                redstoneBlock();
                redstoneOreGlow(4.5, 0.1);
            }
            else
                stone();
            break;
        // Deepslate Redstone Ore: Unlit.
        case 10620:
            if (color.r - color.g > 0.2)
            {
                redstoneBlock();
                if (frame.hasMaterials(MATERIALS_GLOWING_ORES))
                    redstoneOreGlow(4, 0.1);
            }
            else
                deepslate();
            break;
        // Deepslate Redstone Ore: Lit.
        case 10624:
            if (color.r - color.g > 0.2)
            {
                redstoneBlock();
                redstoneOreGlow(4.7, 0.05);
            }
            else
                deepslate();
            break;
        // Cave Vines: No Glow Berries.
        case 10628:
            subsurface = 1;
            break;
        // Cave Vines: With Glow Berries.
        case 10632:
            subsurface = 1;
            if (color.r > 0.64)
            {
                emission = color.r < 0.75 ? 2.5 : 8;
                color = color * float3(1, 0.8, 0.6);
            }
            break;
        // Redstone Lamp: Unlit.
        case 10636:
        {
            fresnel = FRESNEL_INTENSE;
            highlightSmoothness = color.r * 0.5 + 0.2;
            float factor = pow2(highlightSmoothness);
            highlightStrength = factor * 2 + 1;
            smoothness = atMost1(factor * 2);
            break;
        }
        }
    }

    [mutating] void evaluate10640()
    {
        switch (id & ~3u)
        {
        // Redstone Lamp: Lit.
        case 10640:
        {
            fresnel = FRESNEL_INTENSE;
            highlightSmoothness = color.r * 0.35 + 0.2;
            float factor = pow2(highlightSmoothness);
            highlightStrength = factor * 2 + 1;
            smoothness = atMost1(factor * 2);
            if (color.b > 0.1)
            {
                float dotColor = dot(color, color);
                emission = pow2(dotColor);
                color = fastPow1_5(color);
                addedGlow = emission * 0.2;
            }
            break;
        }
        // Repeater, Comparator.
        case 10644:
        {
            color = texel() * tint;
            if (maxDifference(color) > 0.125 || color.b > 0.99)
            {
                if (color.r < 0.999 && color.b > 0.4)
                    color.gb *= 0.5;
                redstoneTorch();
            }
            else
            {
                float factor = pow2(color.g) * 0.6;
                highlightSmoothness = factor;
                highlightStrength = 1 + 2.5 * factor;
                smoothness = factor;
            }
            break;
        }
        // Shroomlight.
        case 10648:
        {
            float dotColor = dot(color, color);
            emission = min(pow8(dotColor * 0.6), 6) * 0.8 + 0.5;
            break;
        }
        // Campfire: Lit.
        case 10652:
        {
            float dotColor = dot(color, color);
            if (color.r > color.b && color.r - color.g < 0.15 && dotColor < 1.4)
                oakWood();
            else if (color.r > color.b || dotColor > 2.9)
            {
                emission = 3.5;
                color *= easeOut2(luma(color));
            }
            break;
        }
        // Soul Campfire: Lit.
        case 10656:
        {
            float dotColor = dot(color, color);
            if (color.r > color.b)
                oakWood();
            else if (color.g - color.r > 0.05 || dotColor > 2.9)
            {
                emission = 2.1;
                color *= easeOut2(luma(color));
            }
            break;
        }
        // Campfire: Unlit, Soul Campfire: Unlit.
        case 10660:
            if (color.r > color.b)
                oakWood();
            break;
        // Observer.
        case 10664:
            if (color.r > 0.1 && color.g + color.b < 0.1)
                redstoneTorch();
            else
                cobblestone();
            break;
        // Wool, Carpet except Lime.
        case 10668:
            grain = 0.77;
            break;
        // Bone Block.
        case 10672:
            polish(color.r * 0.2);
            evenHighlights(0.5);
            grain = 0.33;
            break;
        // Barrel, Beehive, Bee Nest, Honeycomb Block.
        case 10676:
            cobblestone();
            grain = 0.66;
            break;
        // Ochre Froglight.
        case 10680:
            froglights(8);
            break;
        // Verdant Froglight.
        case 10684:
            froglights(16);
            break;
        // Pearlescent Froglight.
        case 10688:
            froglights(24);
            break;
        // Reinforced Deepslate.
        case 10692:
        {
            if (abs(color.r - color.g) < 0.01)
                deepslate();
            else
            {
                float boneFactor = positive(color.r * 1.25 - color.b);
                if (boneFactor < 0.0001)
                    emission = 0.15;
                polish(atMost1(boneFactor * 1.7));
            }
            break;
        }
        // Sculk, Sculk Catalyst, Sculk Vein, Sculk Sensor: Unlit.
        case 10696:
        {
            float boneFactor = positive(color.r * 1.25 - color.b);
            if (boneFactor < 0.0001)
            {
                emission = pow2(positive(color.g - color.r)) * 1.7;
                // Slow waves of light, the same all over a block.
                float2 block = floor(worldPosition.xz + 0.501) + floor(worldPosition.y + 0.501);
                float2 wave = block * 0.01 + 0.003 * frame.seconds;
                emission *= pow2(sampleNoise(wave).r * fastPow1_5(sampleNoise(wave * 0.5).r)) * 6;
            }
            polish(atMost1(boneFactor * 1.7));
            break;
        }
        // Sculk Shrieker.
        case 10700:
        {
            float boneFactor = positive(color.r * 1.25 - color.b);
            if (boneFactor < 0.0001)
            {
                emission = pow2(positive(color.g - color.r)) * 2;
                float2 coordFactor = abs(frac(worldPosition.xz) - 0.5);
                float coordFactorM = max(coordFactor.x, coordFactor.y);
                if (coordFactorM < 0.43)
                    emission += color.g * 7;
            }
            polish(atMost1(boneFactor * 1.7));
            break;
        }
        // Sculk Sensor: Lit.
        case 10704:
            emission = pow2(positive(color.g - color.r)) * 7 + 0.7;
            break;
        // Spawner.
        case 10708:
            polish(color.b + 0.2);
            emission = 7 * float(isColor(color, 110, 4, 83));
            break;
        // Tuff.
        case 10712:
            polish(color.r * 0.4);
            break;
        // Clay.
        case 10716:
            highlightStrength = 2;
            highlightSmoothness = atMost1(pow4(color.g) * 0.5);
            smoothness = highlightSmoothness * 0.7;
            smoothness *= positive(skyLight - 0.95) * 20;
            grain = 0.77;
            break;
        // Gravel, Suspicious Gravel.
        case 10724:
            stone();
            smoothness *= positive(skyLight - 0.95) * 20;
            grain = 1.25;
            break;
        // Potted Stuff: With Subsurface.
        case 10732:
            if (isPottedPlant())
                subsurface = 1;
            break;
        // Structure Block, Jigsaw Block, Test Block, Test Instance Block.
        case 10736:
        {
            float centerGlow = pow2(positive(1 - 1.125 * pow2(fromMiddleSquared())));
            emission = 2.5 * centerGlow + 1;
            color = lerp(color, pow2(color), 0.5);
            break;
        }
        // Chain.
        case 10740:
            lanternMetal();
            break;
        // Soul Sand, Soul Soil.
        case 10744:
            highlightSmoothness = color.r * 0.4;
            smoothness = color.r * 0.25;
            break;
        // Dried Kelp Block.
        case 10748:
            polish(pow2(color.b) * 0.8);
            grain = 0.5;
            break;
        // Bamboo.
        case 10752:
        {
            float3 checkColor = texel();
            if (isColor(checkColor, 55, 90, 21) ||
                isColor(checkColor, 47, 69, 23) ||
                isColor(checkColor, 82, 137, 25) ||
                isColor(checkColor, 103, 161, 36) ||
                isColor(checkColor, 69, 118, 22) ||
                isColor(checkColor, 43, 62, 22) ||
                isColor(checkColor, 105, 144, 34) ||
                isColor(checkColor, 80, 117, 22) ||
                isColor(checkColor, 148, 187, 79) ||
                isColor(checkColor, 86, 129, 18))
                subsurface = 1;
            break;
        }
        // Block of Bamboo, Bamboo Planks.
        case 10756:
            bambooPlanks();
            break;
        // Cherry Planks.
        case 10760:
            cherryPlanks();
            break;
        // Cherry Log, Cherry Wood.
        case 10764:
            if (color.g > 0.33)
                cherryPlanks();
            else
                polish(pow2(color.r));
            break;
        }
    }

    [mutating] void evaluate10768()
    {
        switch (id & ~3u)
        {
        // Torchflower.
        case 10768:
            torchflower();
            break;
        // Potted Torchflower.
        case 10772:
            if (isPottedPlant())
                torchflower();
            break;
        // Crimson Fungus, Warped Fungus.
        case 10776:
        // Weeping Vines, Twisting Vines.
        case 10884:
            netherPlant();
            break;
        // Potted Crimson Fungus, Potted Warped Fungus.
        case 10780:
            if (isPottedPlant())
                netherPlant();
            break;
        // Calibrated Sculk Sensor: Unlit.
        case 10784:
        {
            float3 checkColor = texel();
            if (checkColor.r + checkColor.b > checkColor.g * 2.2 || checkColor.r > 0.99)
            {
                float2 absCoord = abs(fromMiddle);
                float fromEdge = max(absCoord.x, absCoord.y);
                emission = pow2(positive(1 - fromEdge) * color.g) * 5.4 + 1.2 * color.g;
                color.g *= 1 - emission * 0.07;
                color *= color.g;
                grain = 0.66;
            }
            else
            {
                float boneFactor = positive(color.r * 1.25 - color.b);
                if (boneFactor < 0.0001)
                    emission = pow2(positive(color.g - color.r));
                polish(atMost1(boneFactor * 1.7));
            }
            break;
        }
        // Calibrated Sculk Sensor: Lit.
        case 10788:
        {
            float3 checkColor = texel();
            if (checkColor.r + checkColor.b > checkColor.g * 2.2 || checkColor.r > 0.99)
            {
                float2 absCoord = abs(fromMiddle);
                float fromEdge = max(absCoord.x, absCoord.y);
                emission = pow2(positive(1 - fromEdge) * color.g) * 5.4 + 1.2 * color.g;
                color.g *= 1 - emission * 0.07;
                color *= color.g;
                grain = 0.66;
            }
            else
                emission = pow2(positive(color.g - color.r)) * 7 + 0.7;
            break;
        }
        // Oak Door, Poplar Door.
        case 10792:
            oakPlanks();
            break;
        // Spruce Door.
        case 10796:
            sprucePlanks();
            break;
        // Birch Door.
        case 10800:
            birchPlanks();
            break;
        // Jungle Door.
        case 10804:
            junglePlanks();
            break;
        // Acacia Door.
        case 10808:
            acaciaPlanks();
            break;
        // Dark Oak Door.
        case 10812:
            darkOakPlanks();
            break;
        // Mangrove Door.
        case 10816:
            mangrovePlanks();
            break;
        // Crimson Door.
        case 10820:
            crimsonPlanks();
            break;
        // Warped Door.
        case 10824:
            warpedPlanks();
            break;
        // Bamboo Door.
        case 10828:
            bambooPlanks();
            break;
        // Cherry Door.
        case 10832:
            cherryPlanks();
            break;
        // Brewing Stand.
        case 10836:
        {
            float3 coordM = abs(frac(worldPosition) - 0.5);
            float cLength = dot(coordM, coordM) * 1.3333333;
            cLength = pow2(1 - cLength);
            if (color.r + color.g > color.b * 3 && max(coordM.x, coordM.z) < 0.07)
                emission = 2.5 * fastPow1_5(cLength);
            else
                cobblestone();
            break;
        }
        // Lime Concrete.
        case 10840:
            highlightSmoothness = 0.4;
            highlightStrength = 1.5;
            smoothness = 0.3;
            grain = 0.2;
            break;
        // Lime Carpet, Lime Wool.
        case 10844:
            grain = 0.77;
            break;
        // Crafter.
        case 10848:
            highlightSmoothness = pow2(color.b);
            smoothness = max(highlightSmoothness, 0.2);
            if (color.r > 2.5 * (color.g + color.b))
            {
                emission = 4;
                color *= color;
            }
            break;
        // Copper Bulb: BrighterOnes.
        case 10852:
            copperBulb();
            break;
        // Copper Bulb: DimmerOnes.
        case 10856:
            copperBulb();
            emission *= 0.85;
            break;
        // Copper Door.
        case 10860:
        // Copper Trapdoor.
        case 10864:
            copperBlock();
            break;
        // Trial Spawner: NotOminous: Active, Vault: NotOminous: Active.
        case 10868:
            polish(positive(color.b - color.r * 0.5));
            emission = positive(color.r - color.b) * 3;
            color = pow(color, 1 + 0.5 * sqrt(emission));
            break;
        // Trial Spawner: Inactive, Vault: Inactive.
        case 10872:
            polish(positive(color.b - color.r * 0.5));
            break;
        // Trial Spawner: Ominous: Active, Vault: Ominous: Active.
        case 10876:
        {
            float maxComponent = max(max(color.r, color.g), color.b);
            float minComponent = min(min(color.r, color.g), color.b);
            float saturation = (maxComponent - minComponent) / (1 - abs(maxComponent + minComponent - 1));
            polish(positive(color.b - pow2(saturation) * 0.5) * 0.5 + 0.1);
            emission = saturation > 0.5 ? 4 : 0;
            color = pow(color, 1 + (0.3 + 0.5 * color.r) * emission);
            break;
        }
        // Hay Block, Straw Bed.
        case 10888:
            highlightSmoothness = pow2(color.r) * 0.5;
            smoothness = float(color.r > color.g * 2) * 0.3;
            break;
        // Iron Door.
        case 10892:
            ironBlock();
            color *= 0.9;
            break;
        }
    }

    [mutating] void evaluate10896()
    {
        switch (id & ~3u)
        {
        // Iron Trapdoor.
        case 10896:
            ironBlock();
            color *= 0.9;
            break;
        // Candles: Lit, Candle Cakes: Lit.
        case 10900:
        case 10904:
        case 10908:
        case 10912:
        case 10916:
        case 10920:
            candle();
            break;
        // Moss Block, Pale Moss Block.
        case 10924:
            cobblestone();
            break;
        // Pale Oak Planks.
        case 10928:
        // Pale Oak Door.
        case 10936:
            paleOakPlanks();
            break;
        // Pale Oak Log, Pale Oak Wood.
        case 10932:
            if (color.g > 0.45)
                paleOakPlanks();
            else
                paleOakWood();
            break;
        // Resin.
        case 10940:
            polish(color.r * 0.25);
            break;
        // Creaking Heart: Inactive.
        case 10944:
            paleOakWood();
            break;
        // Creaking Heart: Active.
        case 10948:
            paleOakWood();
            if (color.r + color.g > color.b * 4)
                emission = pow2(color.r) * 2.5 + 0.2;
            break;
        // Snow: Layers 1 to 7.
        case 10952:
            snow();
            break;
        // Target Block: Inactive.
        case 10956:
            highlightSmoothness = pow2(color.r) * 0.5;
            smoothness = highlightSmoothness * 0.5;
            break;
        // Target Block: Active.
        case 10960:
            highlightSmoothness = pow2(color.r) * 0.5;
            smoothness = highlightSmoothness * 0.5;
            if (color.r > color.g + color.b)
            {
                if (isColor(color, 220, 74, 74))
                {
                    emission = 5;
                    color *= lerp(1, pow2(color), 0.9);
                }
                else
                {
                    emission = 3;
                    color *= pow2(color);
                }
            }
            break;
        // Sponge.
        case 10964:
            highlightSmoothness = pow2(color.g) * 0.2;
            smoothness = highlightSmoothness * 0.5;
            break;
        // Wet Sponge.
        case 10968:
            highlightSmoothness = color.g * 0.75;
            highlightStrength = 0.3;
            smoothness = highlightSmoothness * 0.25;
            break;
        // Firefly Bush.
        case 10972:
            subsurface = 1;
            color *= 1.5;
            break;
        // Open Eyeblossom.
        case 10976:
            openEyeblossom();
            break;
        // Potted Open Eyeblossom.
        case 10980:
            if (isPottedPlant())
                openEyeblossom();
            break;
        // Copper Torch.
        case 10984:
        {
            float lum = luma(color);
            if (color.g - color.r > 0.22 || lum > 0.99)
                emission = 2.95;
            break;
        }
        // Copper Lantern.
        case 10988:
        {
            float lum = luma(color);
            copperBlock();
            if (color.g - color.r > 0.2 && abs(color.r - color.b) < 0.1 || lum > 0.8)
                emission = 4 * lum;
            break;
        }
        // Sulfur, Potent Sulfur, Sulfur Spike.
        case 10992:
            polish(pow4(max3(color.r, color.g, color.b)) * 0.35);
            break;
        // Chiseled Sulfur, Polished Sulfur, Sulfur Bricks.
        case 10996:
            polish(pow4(max3(color.r, color.g, color.b)) * 0.8);
            grain = 0.77;
            break;
        // Cinnabar.
        case 11000:
            polish(pow4(color.r) * 0.7);
            break;
        // Chiseled Cinnabar, Polished Cinnabar, Cinnabar Bricks.
        case 11004:
            polish(fastPow1_5(color.r) * 0.7);
            grain = 0.5;
            break;
        // Vine, Pale Hanging Moss.
        case 11008:
        {
            subsurface = 3;
            float factor = color.g;
            highlightSmoothness = factor * 0.5;
            highlightStrength = factor * 4 + 2;
            highlightStrength *= 1 - pow4(grazing);
            break;
        }
        // Ice Crystal.
        case 11012:
        {
            fresnel = FRESNEL_INTENSE;
            float factor = pow2(color.g);
            float factor2 = pow2(factor);
            highlightSmoothness = 1 - 0.5 * factor;
            highlightStrength = factor2 * 3.5;
            smoothness = factor;
            emission = pow2(pow2(color.g) * 2 + color.b) * 0.1;
            emission *= fastPow1_5(positive(1 - fromBlockCenter())) * 1.8;
            color = lerp(color, float3(0.5, 0.75, 1), min(0.5, 0.5 * emission));
            grain = 0.33;
            break;
        }
        }
    }
};
