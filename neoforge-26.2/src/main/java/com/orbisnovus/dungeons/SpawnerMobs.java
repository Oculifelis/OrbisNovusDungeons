package com.orbisnovus.dungeons;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.jspecify.annotations.Nullable;

/**
 * {@code orbisnovus_dungeons:spawner_mobs}: picks each spawner's mob from entity type tags, so packs can change them
 * with data. A template's spawner lists its tags in {@code wf_mobs}, most specific first (structure, family, type:
 * {@code orbisnovus:spawner/dungeon/tomb/crypt}, {@code .../dungeon/tomb}, {@code .../dungeon}); the first tag that
 * exists is used, a mob picked from it per spawner. A tag that exists but is empty takes the spawner out. No tag at
 * all keeps the mob the template has.
 *
 * <p>Config {@code spawner_mobs}: "regular" (the default) picks only a tag's minecraft: mobs, except in guard rooms
 * (an elite tag, {@code orbisnovus:spawner/elite/...}), which pick from the whole tag; "mods" picks from the whole
 * tag, "vanilla" only its minecraft: mobs, "fixed" skips the tags and keeps the vanilla mob each template spawner
 * was built with. With {@code guard_room_elites} on, a guard room may hold a champion or mini-boss over the
 * limits below; bosses never.
 *
 * <p>In every mode {@link SpawnerLimits} leaves out bosses, and outside guard rooms mini-bosses and mobs over the
 * health and damage limits: the pick is from the rest of the tag, then the template's own mob; a spawner whose
 * mobs are all left out is taken out. Every spawner placed here is marked, so its mobs stay out of champion and
 * elite upgrades.
 */
public class SpawnerMobs implements StructureProcessor {
    public static final SpawnerMobs INSTANCE = new SpawnerMobs();
    public static final MapCodec<SpawnerMobs> CODEC = MapCodec.unit(INSTANCE);

    @Override
    public StructureTemplate.@Nullable StructureBlockInfo process(LevelReader level, BlockPos offset,
            BlockPos pos, StructureTemplate.StructureBlockInfo original, StructureTemplate.StructureBlockInfo current,
            StructurePlaceSettings settings, @Nullable StructureTemplate template) {
        if (current == null || !current.state().is(Blocks.SPAWNER) || current.nbt() == null) return current;
        String mode = DungeonsConfig.spawnerMobs();
        if (!"fixed".equals(mode)) {
            ListTag tags = current.nbt().getListOrEmpty("wf_mobs");
            for (int i = 0; i < tags.size(); i++) {
                Identifier id = Identifier.tryParse(tags.getStringOr(i, ""));
                if (id == null) continue;
                Optional<HolderSet.Named<EntityType<?>>> set = BuiltInRegistries.ENTITY_TYPE.get(TagKey.create(Registries.ENTITY_TYPE, id));
                if (set.isEmpty()) continue;
                boolean guard = id.getPath().startsWith("spawner/elite/") && DungeonsConfig.guardRoomElites();
                boolean vanillaOnly = "vanilla".equals(mode) || ("regular".equals(mode) && !guard);
                if (set.get().size() == 0) return new StructureTemplate.StructureBlockInfo(current.pos(), Blocks.AIR.defaultBlockState(), null);
                List<Holder<EntityType<?>>> pool = new ArrayList<>();
                for (Holder<EntityType<?>> h : set.get()) {
                    if ((!vanillaOnly || "minecraft".equals(BuiltInRegistries.ENTITY_TYPE.getKey(h.value()).getNamespace()))
                            && SpawnerLimits.allowed(h.value(), guard)) {
                        pool.add(h);
                    }
                }
                if (pool.isEmpty()) break;            // vanilla only and a tag of mod mobs only, or all over the limits: the template's own mob
                RandomSource r = settings.getRandom(current.pos());
                Holder<EntityType<?>> mob = pool.get(r.nextInt(pool.size()));
                CompoundTag nbt = current.nbt().copy();
                CompoundTag entity = new CompoundTag();
                entity.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(mob.value()).toString());
                CompoundTag data = new CompoundTag();
                data.put("entity", entity);
                // custom rules (light 0..15 by default) stand in for the mob's own spawn rules, so a lit room
                // does not stop a monster spawner, as it would a vanilla dungeon's
                data.put("custom_spawn_rules", new CompoundTag());
                nbt.put("SpawnData", data);
                nbt.remove("SpawnPotentials");
                SpawnerLimits.mark(nbt);
                return new StructureTemplate.StructureBlockInfo(current.pos(), current.state(), nbt);
            }
        }
        // the template's own mob stays: a vanilla mob, the same in every copy of the structure, so Just Enough
        // Structures' spawner edits and datapack structure files decide it. Lit rooms still spawn, as above.
        CompoundTag nbt = current.nbt();
        CompoundTag data = nbt.getCompoundOrEmpty("SpawnData");
        Identifier ownId = Identifier.tryParse(data.getCompoundOrEmpty("entity").getStringOr("id", ""));
        EntityType<?> own = ownId == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(ownId).orElse(null);
        // a guard room's own mob may go over the limits too, except in fixed mode, where the limits stay as they were
        boolean guardRoom = !"fixed".equals(mode) && nbt.getBooleanOr("wf_elite", false) && DungeonsConfig.guardRoomElites();
        if (own != null && !SpawnerLimits.allowed(own, guardRoom)) {
            return new StructureTemplate.StructureBlockInfo(current.pos(), Blocks.AIR.defaultBlockState(), null);
        }
        return "fixed".equals(mode) ? current : markTemplateSpawner(current);
    }

    // JES tracks any per-block processor NBT change as a mob replacement. In fixed mode the
    // template owns the mob. Apply only the Orbis spawn rules and provenance in the final pass.
    @Override
    public List<StructureTemplate.StructureBlockInfo> finalizeProcessing(net.minecraft.world.level.ServerLevelAccessor level,
            BlockPos origin, BlockPos pivot, List<StructureTemplate.StructureBlockInfo> originals,
            List<StructureTemplate.StructureBlockInfo> placed, StructurePlaceSettings settings) {
        if (!"fixed".equals(DungeonsConfig.spawnerMobs())) return placed;
        List<StructureTemplate.StructureBlockInfo> result = placed;
        for (int i = 0; i < placed.size(); i++) {
            StructureTemplate.StructureBlockInfo info = placed.get(i);
            if (info.state().is(Blocks.SPAWNER) && info.nbt() != null) {
                if (result == placed) result = new ArrayList<>(placed);
                result.set(i, markTemplateSpawner(info));
            }
        }
        return result;
    }

    private static StructureTemplate.StructureBlockInfo markTemplateSpawner(StructureTemplate.StructureBlockInfo current) {
        CompoundTag nbt = current.nbt().copy();
        CompoundTag data = nbt.getCompoundOrEmpty("SpawnData");
        SpawnerLimits.mark(nbt);
        if (nbt.contains("wf_mobs")) {
            if (!data.contains("custom_spawn_rules")) data.put("custom_spawn_rules", new CompoundTag());
            nbt.put("SpawnData", data);
        }
        return new StructureTemplate.StructureBlockInfo(current.pos(), current.state(), nbt);
    }

    @Override
    public MapCodec<? extends StructureProcessor> codec() {
        return CODEC;
    }
}
