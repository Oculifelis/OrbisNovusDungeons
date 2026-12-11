package com.orbisnovus.dungeons;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.ChatFormatting;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.VanillaGameEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/** An arena's marker is saved with its bell and consumed by the first successful challenge. */
final class ArenaBell {
    private static TagKey<EntityType<?>> pool(String path) {
        return TagKey.create(Registries.ENTITY_TYPE, Identifier.tryParse("orbisnovus_dungeons:arena/" + path));
    }

    private static final TagKey<EntityType<?>> EXCLUDE_FROM_COMMON = pool("exclude_from_common");
    /** Carried by an arena's foe; advancements and other packs can match it. */
    static final String FOE = "orbisnovus.arena_foe";
    private static final String REWARD = "orbisnovus.arena_reward.";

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
                if (challenge(level, dais, tier)) {
                    marker.discard();
                    level.playSound(null, bell, SoundEvents.BELL_RESONATE, SoundSource.HOSTILE, 2.0F, 0.8F);
                    level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, dais.getX() + 0.5, dais.getY() + 1.5, dais.getZ() + 0.5,
                            40, 1.5, 1.0, 1.5, 0.02);
                    title(level, dais, Component.literal("Challenge Accepted").withStyle(ChatFormatting.GOLD),
                            Component.literal("Defeat the arena's champion"));
                }
                return;
            }
        }
    }

    private static boolean challenge(ServerLevel level, BlockPos dais, Tier tier) {
        return draw(level, dais, tier, tier.candidates, false) || draw(level, dais, tier, tier.common, true)
                || place(level, dais, tier.fallback, tier, true);
    }

    private static boolean draw(ServerLevel level, BlockPos dais, Tier tier, TagKey<EntityType<?>> pool, boolean common) {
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
            if (place(level, dais, types.remove(types.size() - 1), tier, false)) return true;
        }
        return false;
    }

    private static boolean place(ServerLevel level, BlockPos pos, EntityType<?> type, Tier tier, boolean fallback) {
        if (!type.canSummon() || type.getWidth() > 7 || type.getHeight() > 7 || !level.hasChunkAt(pos)) return false;
        Entity entity = type.create(level, null, pos, EntitySpawnReason.STRUCTURE, false, false);
        if (!(entity instanceof Mob mob) || !level.noCollision(mob)) return false;
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), EntitySpawnReason.STRUCTURE, null);
        mob.setPersistenceRequired();
        if (fallback) {
            mob.setCustomName(Component.literal(tier.name));
            mob.setCustomNameVisible(true);
            mob.getAttribute(Attributes.MAX_HEALTH).setBaseValue(tier.health);
            mob.setHealth(mob.getMaxHealth());
        }
        mob.addTag(FOE);
        mob.addTag(REWARD + tier.marker.substring("orbisnovus.arena.".length()) + "." + pos.getX() + "." + pos.getY() + "." + pos.getZ());
        return level.tryAddFreshEntityWithPassengers(mob);
    }

    /** The arena's foe fell: a victory chime and title, and a reward chest on the dais (loot table
     * orbisnovus_dungeons:chests/arena/<pool>, replaceable by data packs). */
    static void onDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof Mob mob) || !(mob.level() instanceof ServerLevel level)) return;
        for (String tag : mob.entityTags()) {
            if (!tag.startsWith(REWARD)) continue;
            String[] p = tag.substring(REWARD.length()).split("\\.");
            if (p.length != 4) return;
            BlockPos dais;
            try {
                dais = new BlockPos(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
            } catch (NumberFormatException e) {
                return;
            }
            mob.removeTag(tag);
            BlockPos chest = level.getBlockState(dais).isAir() ? dais : dais.above();
            if (level.hasChunkAt(chest) && level.getBlockState(chest).canBeReplaced()) {
                level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 3);
                RandomizableContainer.setBlockEntityLootTable(level, level.getRandom(), chest, ResourceKey.create(
                        Registries.LOOT_TABLE, Identifier.tryParse("orbisnovus_dungeons:chests/arena/" + p[0])));
            }
            level.playSound(null, chest, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.HOSTILE, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, chest.getX() + 0.5, chest.getY() + 1.0, chest.getZ() + 0.5,
                    60, 1.0, 1.0, 1.0, 0.3);
            title(level, chest, Component.literal("Victory").withStyle(ChatFormatting.GOLD),
                    Component.literal("The arena's reward awaits"));
            return;
        }
    }

    private static void title(ServerLevel level, BlockPos at, Component title, Component subtitle) {
        for (ServerPlayer player : level.players()) {
            if (player.blockPosition().distSqr(at) > 48 * 48) continue;
            player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
            player.connection.send(new ClientboundSetTitleTextPacket(title));
        }
    }
}
