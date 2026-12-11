package com.orbisnovus.dungeons;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import org.slf4j.Logger;

/**
 * Limits on the mobs that structure spawners hold, and the mark that keeps those mobs out of champion and elite
 * upgrades.
 *
 * <ul>
 * <li>{@link #allowed}: a mob in {@code #orbisnovus:spawner_blocked} (mini-bosses and boss-like mobs) or the
 *     loader's bosses tag is never picked, nor one whose default max health or attack damage is over the config
 *     limits ({@code spawner_max_health}, {@code spawner_max_damage}; 0 turns a limit off). {@link SpawnerMobs}
 *     picks from what is left in a spawner's tag; a spawner whose own mob is over the limits with nothing left in its
 *     tag is taken out.</li>
 * <li>{@link #mark}: every spawner {@link SpawnerMobs} places carries {@code orbisnovus_spawner} in its block entity's
 *     persistent data. {@link #onFinalizeSpawn} then gives each mob it spawns Infernal Mobs' "not infernal" marker and
 *     the {@code orbisnovus_spawner} entity tag. Other mods' spawn hooks still run; where Champions is installed,
 *     {@link #hookChampions} turns down its champion roll for a mob carrying the tag. No hard dependency: plain
 *     ids, tags, persistent data and a listener found by name.</li>
 * </ul>
 * Spawners placed before this (old chunks) carry no mark and keep their mobs.
 */
final class SpawnerLimits {
    static final TagKey<EntityType<?>> BLOCKED = TagKey.create(Registries.ENTITY_TYPE, Identifier.parse("orbisnovus:spawner_blocked"));
    static final String MARK = "orbisnovus_spawner";
    /** vanilla boss-like mobs outside the bosses tag, never in any spawner */
    private static final java.util.Set<String> NEVER = java.util.Set.of("minecraft:warden", "minecraft:elder_guardian",
            "minecraft:wither", "minecraft:ender_dragon");
    private static final String DATA = "NeoForgeData";
    /** Champions' event, fired before it turns a mob into a champion; cancelling it keeps the mob plain */
    private static final String CHAMPION_ATTEMPT = "top.theillusivec4.champions.common.event.customEvent.SpawnChampionEvent$Attempt";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<EntityType<?>, double[]> STATS = new ConcurrentHashMap<>();

    private SpawnerLimits() {
    }

    /** why a spawner may not hold this mob ("a boss", "a mini-boss", "over spawner_max_health 40", ...), null if it may */
    static String refusal(EntityType<?> type, boolean guard) {
        if (type.builtInRegistryHolder().is(Tags.EntityTypes.BOSSES) || NEVER.contains(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString())) return "a boss";
        if (guard) return null;
        if (type.builtInRegistryHolder().is(BLOCKED)) return "a mini-boss (#orbisnovus:spawner_blocked)";
        int health = DungeonsConfig.spawnerMaxHealth();
        double damage = DungeonsConfig.spawnerMaxDamage();
        double[] s = stats(type);
        if (health > 0 && s[0] > health) return "over spawner_max_health " + health + " (" + s[0] + ")";
        if (damage > 0 && s[1] > damage) return "over spawner_max_damage " + damage + " (" + s[1] + ")";
        return null;
    }

    /** one log line for a structure spawner taken out because its mob may not be in a spawner */
    static void logRemoved(EntityType<?> type, boolean guard, net.minecraft.core.BlockPos pos) {
        String why = refusal(type, guard);
        LOGGER.info("Structure spawner at {} {} {} removed: {} is {}", pos.getX(), pos.getY(), pos.getZ(),
                BuiltInRegistries.ENTITY_TYPE.getKey(type), why == null ? "not allowed" : why);
    }

    /** whether a spawner may hold this mob */
    static boolean allowed(EntityType<?> type) {
        return allowed(type, false);
    }

    /**
     * whether a spawner may hold this mob; a guard room's (config guard_room_elites) may hold a champion or
     * mini-boss, past {@code #orbisnovus:spawner_blocked} and the health and damage limits, never a boss
     */
    static boolean allowed(EntityType<?> type, boolean guard) {
        if (type.builtInRegistryHolder().is(Tags.EntityTypes.BOSSES) || NEVER.contains(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString())) return false;
        if (guard) return true;
        if (type.builtInRegistryHolder().is(BLOCKED)) return false;
        int health = DungeonsConfig.spawnerMaxHealth();
        double damage = DungeonsConfig.spawnerMaxDamage();
        if (health <= 0 && damage <= 0) return true;
        double[] s = stats(type);
        return (health <= 0 || s[0] <= health) && (damage <= 0 || s[1] <= damage);
    }

    /** default max health and attack damage, 0 where the mob has none */
    @SuppressWarnings("unchecked")
    static double[] stats(EntityType<?> type) {
        return STATS.computeIfAbsent(type, t -> {
            double[] s = new double[2];
            try {
                if (!DefaultAttributes.hasSupplier(t)) return s;
                AttributeSupplier a = DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) t);
                if (a.hasAttribute(Attributes.MAX_HEALTH)) s[0] = a.getBaseValue(Attributes.MAX_HEALTH);
                if (a.hasAttribute(Attributes.ATTACK_DAMAGE)) s[1] = a.getBaseValue(Attributes.ATTACK_DAMAGE);
            } catch (RuntimeException e) {
                // not a living entity: no limits apply
            }
            return s;
        });
    }

    /** marks spawner block entity data as placed by an Orbis structure (persistent data, kept through saves) */
    static void mark(CompoundTag spawner) {
        CompoundTag data = spawner.getCompoundOrEmpty(DATA).copy();
        data.putBoolean(MARK, true);
        spawner.put(DATA, data);
    }

    static void onFinalizeSpawn(FinalizeSpawnEvent event) {
        if (event.getSpawnType() != EntitySpawnReason.SPAWNER) return;
        BlockEntity spawner = event.getSpawner() == null ? null : event.getSpawner().left().orElse(null);
        if (spawner == null || !spawner.getPersistentData().getBooleanOr(MARK, false)) return;
        Mob mob = event.getEntity();
        mob.getPersistentData().putString("InfernalMobsMod", "notInfernal");
        mob.addTag(MARK);
    }

    /** logs the mobs in the spawner tags that the limits leave out, for pack makers */
    static void onServerStarted(ServerStartedEvent event) {
        List<String> out = new ArrayList<>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            boolean tagged = type.builtInRegistryHolder().tags()
                    .anyMatch(t -> t.location().getNamespace().equals("orbisnovus") && t.location().getPath().startsWith("spawner/"));
            if (!tagged || allowed(type)) continue;
            double[] s = stats(type);
            String why = type.builtInRegistryHolder().is(BLOCKED) || type.builtInRegistryHolder().is(Tags.EntityTypes.BOSSES) ? "blocked" : String.format("%.0f health, %.1f damage", s[0], s[1]);
            out.add(BuiltInRegistries.ENTITY_TYPE.getKey(type) + " (" + why + ")");
        }
        if (!out.isEmpty()) LOGGER.info("Structure spawners leave out {} mobs: {}", out.size(), String.join(", ", out));
    }

    /** Where Champions is installed, cancels its champion roll for a mob from a marked spawner. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void hookChampions(IEventBus bus) {
        if (!ModList.get().isLoaded("champions")) return;
        try {
            Class<Event> attempt = (Class) Class.forName(CHAMPION_ATTEMPT);
            Method champion = attempt.getMethod("getChampion");
            Method living = champion.getReturnType().getMethod("getLivingEntity");
            bus.addListener(EventPriority.HIGHEST, false, attempt, (Event event) -> {
                try {
                    Object e = living.invoke(champion.invoke(event));
                    if (e instanceof Optional<?> o) e = o.orElse(null);
                    if (e instanceof Entity entity && entity.entityTags().contains(MARK) && event instanceof ICancellableEvent c) {
                        c.setCanceled(true);
                    }
                } catch (ReflectiveOperationException ignored) {
                    // a Champions version without these methods: its roll goes ahead
                }
            });
        } catch (ReflectiveOperationException | LinkageError e) {
            LOGGER.warn("Champions is installed but its spawn event wasn't found; spawner mobs may become champions");
        }
    }
}
