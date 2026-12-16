// What things are made of, as far as it matters to ipbr.slang.
module surface_material;

// Mirrored in SurfaceMaterial.java, which has to name them in the same order. The groups are those that ipbr.slang
// deals with together.
public enum SurfaceMaterial : uint
{
    // Glows if its block does.
    Unknown,
    // Blocks from here on, until PlainObject. This one is matte and never glows.
    PlainBlock,
    // Rock and ground.
    Stone, StoneBricks, Cobblestone, Granite, PolishedGranite, Diorite, PolishedDiorite, Andesite, PolishedAndesite,
    Deepslate, PolishedDeepslate, ReinforcedDeepslate, Tuff, Calcite, Dripstone, Sulfur, PolishedSulfur, Cinnabar,
    PolishedCinnabar, Bedrock, Dirt, GrassBlock, SnowyGrassBlock, WetFarmland, Gravel, Clay, Sand, RedSand, Sandstone,
    RedSandstone, Snow, PackedIce, BlueIce, IceCrystal,
    // Wood.
    OakPlanks, OakLog, SprucePlanks, SpruceLog, BirchPlanks, BirchLog, JunglePlanks, JungleLog, AcaciaPlanks,
    AcaciaLog, DarkOakPlanks, DarkOakLog, MangrovePlanks, MangroveLog, CherryPlanks, CherryLog, PaleOakPlanks,
    PaleOakLog, CreakingHeart, ActiveCreakingHeart, Resin, BambooPlanks, CrimsonPlanks, CrimsonStem, WarpedPlanks,
    WarpedStem, NoteBlock, Barrel,
    // Plants, mushrooms and what else grows.
    Plant, Leaves, Vine, LilyPad, Cactus, Bamboo, Torchflower, OpenEyeblossom, FireflyBush, GlowBerries, NetherFungus,
    PottedPlant, PottedTorchflower, PottedOpenEyeblossom, PottedNetherFungus, BrownMushroomBlock, RedMushroomBlock,
    MushroomStem, Shroomlight, GlowLichen, LitSeaPickle, Coral, Pumpkin, JackOLantern, Melon, Hay, DriedKelp, Sponge,
    WetSponge, Egg,
    // Metals, gems and their ores.
    IronBars, IronBlock, IronDoor, RawIronBlock, IronOre, DeepslateIronOre, CopperBlock, RawCopperBlock, CopperOre,
    DeepslateCopperOre, BrightCopperBulb, DimCopperBulb, GoldBlock, RawGoldBlock, GoldOre, DeepslateGoldOre,
    RedstoneBlock, RedstoneOre, DeepslateRedstoneOre, LitRedstoneOre, LitDeepslateRedstoneOre, DiamondBlock,
    DiamondOre, DeepslateDiamondOre, EmeraldBlock, EmeraldOre, DeepslateEmeraldOre, LapisBlock, LapisOre,
    DeepslateLapisOre, AmethystBlock, AmethystCluster, QuartzBlock, CoalBlock, NetheriteBlock,
    // The Nether and the End.
    Netherrack, CrimsonNylium, WarpedNylium, Blackstone, GildedBlackstone, Basalt, SoulSand, MagmaBlock, NetherBricks,
    RedNetherBricks, NetherGoldOre, NetherQuartzOre, AncientDebris, Obsidian, CryingObsidian, RespawnAnchor,
    ChargedRespawnAnchor, EndStone, Purpur, EndPortalFrame, ActiveEndPortalFrame, LivingChorusFlower,
    DeadChorusFlower, DragonEgg,
    // Crafted blocks.
    Prismarine, DarkPrismarine, Terracotta, GlazedTerracotta, Concrete, ConcretePowder, Wool, BoneBlock, Anvil,
    WaterCauldron, PowderSnowCauldron, LavaCauldron, Rail, Lever, Repeater, Observer, Crafter, Target, HitTarget,
    BrewingStand, EnchantingTable, CommandBlock, StructureBlock, Spawner, TrialSpawner, ActiveTrialSpawner,
    OminousTrialSpawner,
    // What gives light, and sculk.
    Lava, Fire, SoulFire, Torch, SoulTorch, CopperTorch, RedstoneTorch, RedstoneWire, RedstoneLamp, LitRedstoneLamp,
    Lantern, SoulLantern, CopperLantern, Chain, LitCandle, Campfire, SoulCampfire, UnlitCampfire, LitFurnace,
    LitSmoker, LitBlastFurnace, Glowstone, SeaLantern, EndRod, Beacon, OchreFroglight, VerdantFroglight,
    PearlescentFroglight, Sculk, SculkShrieker, ActiveSculkSensor, CalibratedSculkSensor, ActiveCalibratedSculkSensor,
    // Everything else. Likewise matte and without a glow.
    PlainObject,
    // Block entities and entities.
    Sign, Chest, EnderChest, Conduit, Bell, CopperChest, EnchantingBook, EndCrystal, LightningBolt, IronGolem, Blaze,
    Creeper, Drowned, Guardian, ElderGuardian, Endermite, Ghast, GlowSquid, MagmaCube, Stray, Vex, Witch, Wither,
    ExperienceOrb, Allay, EntityFlame, Minecart, Bogged, Piglin, Creaking, Parched, ZombieNautilus, DragonFireball,
    // Items. Some entities are made of the same.
    ArmorTrim, WoodenTool, StoneTool, IronTool, GoldenTool, DiamondTool, NetheriteTool, CopperTool, Trident, Shield,
    TurtleHelmet, Bucket, LavaBucket, SpectralArrow, EndCrystalItem, GlowingBottle, EnderPearl, EnderEye, BlazeRod,
    FireCharge, GlowstoneDust, PrismarineCrystals, AmethystShard, EchoShard, NetherStar, ChorusFruit, Clock, Compass,
    Totem, TrialKey, GhastHarness,
};
