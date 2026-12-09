package com.orbisnovus.dungeons;

import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Adds the orbisnovus_settlements village houses to the vanilla village pools when a server starts: every pool
 * {@code orbisnovus_settlements:village/<type>/houses} goes into {@code minecraft:village/<type>/houses}. The config
 * says whether they are added beside the vanilla houses (default), replace them, or stay out. The pool's fields are
 * found by type, not name: a Forge 1.20.1 game runs with SRG field names.
 */
public final class VillageAdditions {
    private static final Logger LOG = LoggerFactory.getLogger("orbisnovus_dungeons");
    private static final String NS = "orbisnovus_settlements";

    private VillageAdditions() {
    }

    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        String mode = DungeonsConfig.villageHouses();
        if ("off".equals(mode)) return;
        Registry<StructureTemplatePool> pools = event.getServer().registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        int mult = DungeonsConfig.villageWeight();
        for (Map.Entry<ResourceKey<StructureTemplatePool>, StructureTemplatePool> e : pools.entrySet()) {
            ResourceLocation id = e.getKey().location();
            if (!NS.equals(id.getNamespace()) || !id.getPath().startsWith("village/")) continue;
            StructureTemplatePool target = pools.get(ResourceLocation.withDefaultNamespace(id.getPath()));
            if (target == null) continue;
            try {
                int added = merge(target, e.getValue(), "replace".equals(mode), mult);
                LOG.info("{} {} village pieces into minecraft:{}", "replace".equals(mode) ? "Replaced with" : "Added", added, id.getPath());
            } catch (ReflectiveOperationException ex) {
                LOG.error("Could not add {} to the vanilla village pool", id, ex);
            }
        }
    }

    private static Field field(Class<?> type) throws NoSuchFieldException {
        for (Field f : StructureTemplatePool.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) return f;
        }
        throw new NoSuchFieldException("StructureTemplatePool field of type " + type.getSimpleName());
    }

    @SuppressWarnings("unchecked")
    private static int merge(StructureTemplatePool target, StructureTemplatePool ours, boolean replace, int mult)
            throws ReflectiveOperationException {
        Field rawF = field(List.class), listF = field(ObjectArrayList.class), maxF = field(int.class);
        rawF.setAccessible(true);
        listF.setAccessible(true);
        maxF.setAccessible(true);
        List<Pair<StructurePoolElement, Integer>> raw = new ArrayList<>(replace ? List.of()
                : (List<Pair<StructurePoolElement, Integer>>) rawF.get(target));
        ObjectArrayList<StructurePoolElement> list = (ObjectArrayList<StructurePoolElement>) listF.get(target);
        if (replace) list.clear();
        int n = 0;
        for (Pair<StructurePoolElement, Integer> p : (List<Pair<StructurePoolElement, Integer>>) rawF.get(ours)) {
            int w = p.getSecond() * mult;
            raw.add(Pair.of(p.getFirst(), w));
            for (int i = 0; i < w; i++) list.add(p.getFirst());
            n++;
        }
        rawF.set(target, raw);
        maxF.setInt(target, Integer.MIN_VALUE);
        return n;
    }
}
