package com.orbisnovus.dungeons;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.level.block.entity.BlockEntity;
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
 *     the {@code orbisnovus_spawner} entity tag, and where a champion mod that upgrades spawner mobs is installed
 *     (Champions on NeoForge), runs the mob's own spawn setup without the other mods' spawn hooks. No hard
 *     dependency: plain ids, tags and persistent data.</li>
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
    /** champion mods that upgrade spawner mobs whatever the spawn reason, and are stopped by skipping the spawn hooks */
    private static final String[] CHAMPIONS = {"champions"};
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<EntityType<?>, double[]> STATS = new ConcurrentHashMap<>();
    private static Boolean champions;

    private SpawnerLimits() {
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
        if (championsLoaded() && !event.isCanceled()) {
            // Champions upgrades in this event whatever the spawn reason: the mob's own setup runs here instead
            // (Orbis spawners hold a bare mob id, so the spawner would have run it), and the event stops
            event.setCanceled(true);
            mob.finalizeSpawn(event.getLevel(), event.getDifficulty(), event.getSpawnType(), event.getSpawnData());
        }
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

    private static boolean championsLoaded() {
        if (champions == null) {
            boolean any = false;
            for (String id : CHAMPIONS) any |= ModList.get().isLoaded(id);
            champions = any;
        }
        return champions;
    }
}
