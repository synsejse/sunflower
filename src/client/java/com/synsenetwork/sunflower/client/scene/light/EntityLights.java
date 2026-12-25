package com.synsenetwork.sunflower.client.scene.light;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.squid.GlowSquid;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.cubemob.MagmaCube;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.projectile.arrow.SpectralArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball;
import net.minecraft.world.entity.projectile.hurtingprojectile.Fireball;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The lights of everything that moves: burning and glowing entities, items on the ground and in hands, and explosions.
 * A light keeps its slot for as long as it is there, since last frame's reservoirs refer to it by that. Render thread
 * only.
 */
public final class EntityLights {
    /** {@code ENTITY_LIGHT_SLOTS} in {@code scene_effects.slang}. */
    public static final int SLOTS = 31;

    /**
     * @param position in world space
     * @param radius   half the side of a cube that holds everything which belongs to the light's owner
     * @param radiance as in {@link BlockEmitters.Emitter}
     */
    public record Light(Vec3 position, float radius, Vector3fc radiance, float range) {
    }

    /** What a kind of entity or item gives off, wherever it is. */
    record Glow(Vector3fc radiance, float range) {
        float brightness() {
            return this.radiance.get(this.radiance.maxComponent());
        }
    }

    private record Candidate(int id, Light light, double priority) {
    }

    private record Explosion(int id, Vec3 center, float radius, long startTick) {
    }

    private static final int NO_OWNER = 0;

    private static final double MAX_DISTANCE = 64;
    private static final double FADE_START_DISTANCE = 48;

    // A light of intensity 1 is as bright as a torch. BlockEmitters has the same curve for light levels.
    private static final float RADIANCE_OF_A_TORCH = 7;
    private static final float RANGE_OF_A_TORCH = 17.5f;

    private static final float CUBE_MARGIN = 0.1f;
    private static final float MIN_CUBE_RADIUS = 0.2f;
    private static final float GLOWING_EFFECT_INTENSITY = 0.1f;

    private static final float EXPLOSION_TICKS = 10;
    private static final float EXPLOSION_STRENGTH = 4;
    private static final float EXPLOSION_CUBE_RADIUS = 0.5f;
    private static final float RADIUS_OF_TNT = 4;

    private static final float DRAGON_DEATH_TICKS = 200;
    /** Next to a torch, just before the dragon is gone. */
    private static final float DRAGON_DEATH_STRENGTH = 80;
    private static final float DRAGON_DEATH_RANGE = 60;

    private static final float FIRE_RED = 2.25f * 3.7f;
    private static final float FIRE_GREEN = 0.83f * 3.7f;
    private static final float FIRE_BLUE = 0.27f * 3.7f;

    private final BlockEmitters blockEmitters;
    private final Map<Item, Glow> itemGlows = new IdentityHashMap<>();

    // From Complementary's shadowEntityLightMaterials.glsl. What it makes too dim to see is left out.
    private final Glow magma = this.glow(FIRE_RED * 0.5f, FIRE_GREEN * 0.5f, FIRE_BLUE * 0.5f, 0.004f);
    private final Glow crystal = this.glow(5, 1.5f, 4, 0);
    private final Glow aquatic = this.glow(1, 1.5f, 1.5f, 0.2f);
    private final Glow spirit = this.glow(0.45f, 0.45f, 0.45f, 0.15f);
    private final Glow experience = this.glow(0.75f, 0.75f, 0.35f, 0.175f);
    private final Glow charge = this.glow(0.315f, 1.225f, 2.1f, 0);
    private final Glow spectral = this.glow(0.25f, 0.12f, 0.04f, 0.05f);

    private final Light[] slots = new Light[SLOTS];
    private final int[] owners = new int[SLOTS];
    private final List<Candidate> candidates = new ArrayList<>();
    private final List<Explosion> explosions = new ArrayList<>();
    private int lastExplosionId = NO_OWNER;
    private @Nullable ClientLevel level;

    public EntityLights(BlockEmitters blockEmitters) {
        this.blockEmitters = blockEmitters;
        Glow blaze = this.glow(FIRE_RED * 0.005f, FIRE_GREEN * 0.005f, FIRE_BLUE * 0.005f, 0.2f);
        this.itemGlows.put(Items.BLAZE_ROD, blaze);
        this.itemGlows.put(Items.BLAZE_POWDER, blaze);
        this.itemGlows.put(Items.GLOWSTONE_DUST, this.glow(0.034f, 0.018f, 0.008f, 0.2f));
        this.itemGlows.put(Items.PRISMARINE_CRYSTALS, this.glow(0.017f, 0.021f, 0.026f, 0.2f));
        this.itemGlows.put(Items.NETHER_STAR, this.glow(0.02f, 0.02f, 0.02f, 0.2f));
        this.itemGlows.put(Items.TRIDENT, this.aquatic);
        BlockEmitters.Emitter lava = this.blockEmitters.of(Blocks.LAVA.defaultBlockState());
        this.itemGlows.put(Items.LAVA_BUCKET, new Glow(lava.radiance(), lava.range()));
    }

    /** {@code null} where there is no light. Valid until the next {@link #finish}. */
    public @Nullable Light[] slots() {
        return this.slots;
    }

    /** Adds the flash of an explosion that has just happened. */
    public void explode(Vec3 center, float radius) {
        if (this.level == null) {
            return;
        }

        // Entities have positive ids.
        this.explosions.add(new Explosion(--this.lastExplosionId, center, radius, this.level.getGameTime()));
    }

    public void beginFrame(ClientLevel level) {
        if (level != this.level) {
            this.clear();
            this.level = level;
        }
        this.candidates.clear();
    }

    /** Called once per entity from the level extractor, including entities outside the frustum. */
    public void collect(Entity entity, float partialTicks, Vec3 camera) {
        if (entity.isSpectator() || entity.distanceToSqr(camera) > MAX_DISTANCE * MAX_DISTANCE) {
            return;
        }

        Glow glow = this.glowOf(entity);
        if (glow == null) {
            return;
        }

        Vec3 position = entity.getPosition(partialTicks).add(0, entity.getBbHeight() * 0.5, 0);
        float radius = Math.max(Math.max(entity.getBbWidth(), entity.getBbHeight()) * 0.5f + CUBE_MARGIN,
                MIN_CUBE_RADIUS);
        this.addCandidate(entity.getId(), new Light(position, radius, glow.radiance, glow.range), camera);
    }

    public void finish(float partialTicks, Vec3 camera) {
        if (!this.explosions.isEmpty()) {
            this.addExplosions(this.level.getGameTime(), partialTicks, camera);
        }

        this.candidates.sort(Comparator.comparingDouble(Candidate::priority).reversed());
        this.assignSlots(this.candidates.subList(0, Math.min(this.candidates.size(), SLOTS)));
    }

    private void addExplosions(long gameTime, float partialTicks, Vec3 camera) {
        BlockEmitters.Emitter fire = this.blockEmitters.of(Blocks.FIRE.defaultBlockState());
        for (Iterator<Explosion> iterator = this.explosions.iterator(); iterator.hasNext(); ) {
            Explosion explosion = iterator.next();
            // Subtracted first: a float can't hold the time of an old world.
            float remaining = 1 - (gameTime - explosion.startTick + partialTicks) / EXPLOSION_TICKS;
            if (remaining <= 0) {
                iterator.remove();
                continue;
            }

            float size = Math.clamp(explosion.radius / RADIUS_OF_TNT, 0.25f, 2);
            float strength = EXPLOSION_STRENGTH * size * Math.min(remaining * remaining, 1);
            this.addCandidate(explosion.id, new Light(explosion.center, EXPLOSION_CUBE_RADIUS,
                    fire.radiance().mul(strength, new Vector3f()), fire.range()), camera);
        }
    }

    /** Lights fade with the distance, so that none pops up or vanishes at once. */
    private void addCandidate(int id, Light light, Vec3 camera) {
        double distance = light.position.distanceTo(camera);
        double fade = Math.clamp((MAX_DISTANCE - distance) / (MAX_DISTANCE - FADE_START_DISTANCE), 0, 1);
        if (fade == 0) {
            return;
        }

        Vector3f radiance = light.radiance.mul((float) fade, new Vector3f());
        double priority = radiance.get(radiance.maxComponent()) / (1 + distance * distance);
        Light faded = new Light(light.position, light.radius, radiance, light.range);
        this.candidates.add(new Candidate(id, faded, priority));
    }

    private void assignSlots(List<Candidate> candidates) {
        Arrays.fill(this.slots, null);
        List<Candidate> newcomers = new ArrayList<>();
        for (Candidate candidate : candidates) {
            int slot = 0;
            while (slot < SLOTS && this.owners[slot] != candidate.id) {
                slot++;
            }

            if (slot < SLOTS) {
                this.slots[slot] = candidate.light;
            } else {
                newcomers.add(candidate);
            }
        }

        Iterator<Candidate> remaining = newcomers.iterator();
        for (int slot = 0; slot < SLOTS; slot++) {
            if (this.slots[slot] != null) {
                continue;
            }

            this.owners[slot] = NO_OWNER;
            if (remaining.hasNext()) {
                Candidate candidate = remaining.next();
                this.owners[slot] = candidate.id;
                this.slots[slot] = candidate.light;
            }
        }
    }

    private @Nullable Glow glowOf(Entity entity) {
        if (entity.displayFireAnimation()) {
            return this.fire();
        }

        Glow own = switch (entity) {
            case Blaze ignored -> this.fire();
            case Fireball ignored -> this.fire();
            case MagmaCube ignored -> this.magma;
            case EndCrystal ignored -> this.crystal;
            case EnderDragon dragon when dragon.dragonDeathTime > 0 -> this.dying(dragon);
            case DragonFireball ignored -> this.crystal;
            case GlowSquid squid when squid.getDarkTicksRemaining() > 0 -> null;
            case GlowSquid ignored -> this.aquatic;
            case Drowned ignored -> this.aquatic;
            case ThrownTrident ignored -> this.aquatic;
            case Vex ignored -> this.spirit;
            case Allay ignored -> this.spirit;
            case ExperienceOrb ignored -> this.experience;
            case Creeper creeper when creeper.isPowered() -> this.charge;
            case SpectralArrow ignored -> this.spectral;
            case ItemEntity item -> this.glowOf(item.getItem());
            case ItemFrame frame -> this.glowOf(frame.getItem());
            // LightGrid takes care of the player's own hands.
            case LivingEntity living when living != Minecraft.getInstance().player -> this.glowInHands(living);
            default -> null;
        };
        if (own != null || !Minecraft.getInstance().shouldEntityAppearGlowing(entity)) {
            return own;
        }

        int color = entity.getTeamColor();
        return this.glow(ARGB.redFloat(color), ARGB.greenFloat(color), ARGB.blueFloat(color),
                GLOWING_EFFECT_INTENSITY);
    }

    private Glow fire() {
        BlockEmitters.Emitter fire = this.blockEmitters.of(Blocks.FIRE.defaultBlockState());
        return new Glow(fire.radiance(), fire.range());
    }

    /** What shines out of a dragon as it dies, more and more until the end: the white and pink of vanilla's rays. */
    private Glow dying(EnderDragon dragon) {
        float progress = Math.min(dragon.dragonDeathTime / DRAGON_DEATH_TICKS, 1);
        float brightness = RADIANCE_OF_A_TORCH * DRAGON_DEATH_STRENGTH * progress * progress;
        return new Glow(new Vector3f(1, 0.4f, 1).mul(brightness), DRAGON_DEATH_RANGE);
    }

    /** That of the hand with the brighter item, {@code null} if neither gives light. */
    @Nullable Glow glowInHands(LivingEntity entity) {
        Glow main = this.glowOf(entity.getMainHandItem());
        Glow other = this.glowOf(entity.getOffhandItem());
        if (main == null || other == null) {
            return main != null ? main : other;
        }
        return main.brightness() >= other.brightness() ? main : other;
    }

    /** {@code null} for items that don't glow. */
    @Nullable Glow glowOf(ItemStack stack) {
        Glow glow = this.itemGlows.get(stack.getItem());
        if (glow != null || !(stack.getItem() instanceof BlockItem item)) {
            return glow;
        }

        // Sea pickles only glow under water.
        BlockState state = item.getBlock().defaultBlockState().trySetValue(BlockStateProperties.WATERLOGGED, false);
        if (state.getLightEmission() == 0) {
            return null;
        }

        BlockEmitters.Emitter emitter = this.blockEmitters.of(state);
        return new Glow(emitter.radiance(), emitter.range());
    }

    /**
     * Takes a color of Complementary's, gamma-encoded and with its strength in it, and the intensity it has at least.
     * Black gives no light.
     */
    private @Nullable Glow glow(float red, float green, float blue, float minIntensity) {
        Vector3f linear = new Vector3f(red * red, green * green, blue * blue);
        float brightest = linear.get(linear.maxComponent());
        if (brightest <= 0) {
            return null;
        }

        float intensity = Math.clamp((float) Math.pow((red + green + blue) * 0.11f, 2.75f), minIntensity, 1);
        return new Glow(linear.mul(RADIANCE_OF_A_TORCH * intensity / brightest),
                RANGE_OF_A_TORCH * (float) Math.sqrt(intensity));
    }

    /** Forgets all lights, whose ids mean something else in the next world. */
    public void clear() {
        Arrays.fill(this.slots, null);
        Arrays.fill(this.owners, NO_OWNER);
        this.candidates.clear();
        this.explosions.clear();
        this.level = null;
    }
}
