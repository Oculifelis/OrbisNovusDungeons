package com.orbisnovus.dungeons;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.VanillaGameEvent;

/** An arena's marker is saved with its bell and consumed by the first successful challenge. */
final class ArenaBell {
    private static TagKey<EntityType<?>> pool(String path) {
        return TagKey.create(Registries.ENTITY_TYPE, Identifier.tryParse("orbisnovus_dungeons:arena/" + path));
    }

    private static final TagKey<EntityType<?>> EXCLUDE_FROM_COMMON = pool("exclude_from_common");

    private enum Tier {
        CHAMPION("champions", EntityTypes.VINDICATOR, "Keeper of the Lists", 48),
        MINIBOSS("minibosses", EntityTypes.RAVAGER, "The Millbreaker", 110),
        BOSS("bosses", EntityTypes.EVOKER, "The Eclipse Regent", 120);

        final String marker;
        final TagKey<EntityType<?>> candidates;
        final TagKey<EntityType<?>> common;
        final EntityType<? extends Mob> fallback;
        final String name;
        final int health;

        Tier(String pool, EntityType<? extends Mob> fallback, String name, int health) {
            this.marker = "orbisnovus.arena." + pool;
            this.candidates = pool(pool);
            this.common = pool("common/" + pool);
            this.fallback = fallback;
            this.name = name;
            this.health = health;
        }
    }

    static void onRing(VanillaGameEvent event) {
        if (event.getVanillaEvent() != GameEvent.BLOCK_CHANGE
                || !(event.getLevel() instanceof ServerLevel level) || level.getDifficulty() == Difficulty.PEACEFUL) return;
        BlockPos bell = BlockPos.containing(event.getEventPosition());
        var state = level.getBlockState(bell);
        if (!state.is(Blocks.BELL)) return;
        BlockPos dais = bell.relative(state.getValue(BellBlock.FACING), 8).below();
        for (Marker marker : level.getEntitiesOfClass(Marker.class, new AABB(bell).inflate(0.125))) {
            for (Tier tier : Tier.values()) {
                if (!marker.entityTags().contains(tier.marker)) continue;
                if (challenge(level, dais, tier)) marker.discard();
                return;
            }
        }
    }

    private static boolean challenge(ServerLevel level, BlockPos dais, Tier tier) {
        return draw(level, dais, tier.candidates, false) || draw(level, dais, tier.common, true)
                || place(level, dais, tier.fallback, tier);
    }

    private static boolean draw(ServerLevel level, BlockPos dais, TagKey<EntityType<?>> pool, boolean common) {
        List<EntityType<?>> types = new ArrayList<>();
        BuiltInRegistries.ENTITY_TYPE.get(pool).ifPresent(tag -> {
            for (var holder : tag) {
                if (!common || !holder.is(EXCLUDE_FROM_COMMON)) types.add(holder.value());
            }
        });
        // Draw without replacement. A blocked or incompatible type cannot starve other entries.
        while (!types.isEmpty()) {
            int index = level.getRandom().nextInt(types.size());
            Collections.swap(types, index, types.size() - 1);
            if (place(level, dais, types.remove(types.size() - 1), null)) return true;
        }
        return false;
    }

    private static boolean place(ServerLevel level, BlockPos pos, EntityType<?> type, Tier fallback) {
        if (!type.canSummon() || type.getWidth() > 7 || type.getHeight() > 7 || !level.hasChunkAt(pos)) return false;
        Entity entity = type.create(level, null, pos, EntitySpawnReason.STRUCTURE, false, false);
        if (!(entity instanceof Mob mob) || !level.noCollision(mob)) return false;
        mob.setPersistenceRequired();
        if (fallback != null) {
            mob.setCustomName(Component.literal(fallback.name));
            mob.setCustomNameVisible(true);
            mob.getAttribute(Attributes.MAX_HEALTH).setBaseValue(fallback.health);
            mob.setHealth(mob.getMaxHealth());
        }
        return level.tryAddFreshEntityWithPassengers(mob);
    }
}
