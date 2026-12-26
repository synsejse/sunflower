// The last word of a vertex in DefaultVertexFormat.BLOCK. Vanilla keeps block and sky light in its lower bytes and
// leaves the upper ones at 0, where the mod puts what it knows of the quad. Those mean something else for each kind of
// geometry. Mirrored in LightWord.java, which writes it.
module vertex_light_word;

// How foliage takes light, in the order of FoliageType.Shading.
public enum Foliage : uint
{
    None,
    // Grass, flowers and crops. They are lit like the ground they grow on, whichever way their quads face.
    Plant,
    Leaves,
    // Falling leaves and all other particles, which take light from all around. No vertex says so, see loadSurface.
    Particle,
};

// How wind moves it, in the order of FoliageType.Wave.
public enum FoliageWave : uint
{
    None,
    Plant,
    Leaves,
    FireflyBush,
};

// Mirrored in TranslucentBlock. Entities, particles and all other blocks have none.
public enum TranslucentBlock : uint
{
    None,
    Water,
    // A water surface seen from within the water.
    WaterInside,
    Glass,
    StainedGlass,
    TintedGlass,
    Ice,
    Slime,
    Honey,
};

public bool isWater(TranslucentBlock block)
{
    return block == TranslucentBlock::Water || block == TranslucentBlock::WaterInside;
}

public struct LightWord
{
    uint bits;

    public __init(uint bits)
    {
        this.bits = bits;
    }

    uint field(uint shift, uint size)
    {
        return bits >> shift & ((1u << size) - 1);
    }

    // Of the block and the sky, 1 at level 15.
    public property float2 light
    {
        get { return float2(field(0, 8), field(16, 8)) / 240; }
    }

    // Of dynamic geometry: what DynamicVertexConsumer says that vanilla draws over the texture, see
    // entity_effects.slang.
    public property uint effects
    {
        get { return field(8, 8); }
    }

    // Of particles: how much of vanilla's block light is their own, from SingleQuadParticleMixin.
    public property float ownLight
    {
        get { return field(24, 8) / 240.0; }
    }

    // Of solid and cutout terrain, from FoliageMesher.
    public property float waveStrength
    {
        get { return field(8, 6) / 63.0; }
    }

    public property FoliageWave wave
    {
        get { return FoliageWave(field(14, 2)); }
    }

    public property Foliage foliage
    {
        get { return Foliage(field(24, 2)); }
    }

    // Whether the upper edge of a distant block's side looks like its top, from DistantMesher.
    public property bool hasFringe
    {
        get { return field(26, 1) != 0; }
    }

    // Whether it gives way to whoever walks through it.
    public property bool bends
    {
        get { return field(27, 1) != 0; }
    }

    // How much the model lights it up by itself, 1 at level 15, from SelfLitQuads.
    public property float modelLight
    {
        get { return field(28, 4) / 15.0; }
    }

    // Of translucent terrain, from TranslucentMaterials and DistantMesher.
    public property TranslucentBlock translucentBlock
    {
        get { return TranslucentBlock(field(8, 4)); }
    }

    // The end of a glass pane that another pane continues, or the surface of water that more water falls into.
    public property bool isCovered
    {
        get { return field(12, 1) != 0; }
    }

    // Which neighbours of a glass block are the same glass, see connectedUv in water_glass.slang.
    public property uint connections
    {
        get { return isWater(translucentBlock) ? 0 : field(24, 8); }
    }

    // How much of the air that water can take in it has got from falling. More where it lands, see FallingWater.
    public property float air
    {
        get { return isWater(translucentBlock) ? field(24, 8) / 200.0 : 0; }
    }
};
