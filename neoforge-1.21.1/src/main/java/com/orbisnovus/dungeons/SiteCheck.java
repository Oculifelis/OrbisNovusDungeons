package com.orbisnovus.dungeons;

import java.util.Map;
import java.util.Collections;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

/**
 * Where a surface structure may stand: on dry, even ground of its own biomes. Nine points are read, the footprint's
 * middle first, then its corners and edge middles (half-width {@code h} round the start piece's middle, whatever the
 * rotation). A spot is turned down when
 * <ul>
 * <li>a point is in a river, ocean, beach or swamp biome the structure doesn't list as its own;</li>
 * <li>the middle, or more than one other point, is under water (unless that water is a biome it lists, e.g. a
 *     sunken temple's ocean);</li>
 * <li>the ground heights spread more than the structure's size allows (6 blocks for a small one, up to 16).</li>
 * </ul>
 * Without this a settlement in a river was raised on a square pad of land by its beard. The middle point goes first
 * and turns down most spots at once, then the corners, and a spot stops being read as soon as it fails, so
 * structure searches (/locate) stay quick.
 */
public final class SiteCheck {
    // weak keys: a closed world's pools (and the templates they hold) are let go
    private static final Map<StructureTemplatePool, Integer> FOOTPRINT = Collections.synchronizedMap(new WeakHashMap<>());
    private static final int[] ORDER = {4, 0, 8, 2, 6, 1, 7, 3, 5};   // middle, corners, edge middles

    private SiteCheck() {
    }

    /** Biomes a surface structure keeps out of unless it lists them: rivers, oceans, beaches and swamps by default.
     *  Data: biome tag {@code orbisnovus:site_check/avoid}. */
    public static final TagKey<Biome> AVOID = TagKey.create(Registries.BIOME, ResourceLocation.tryParse("orbisnovus:site_check/avoid"));

    /** A water or shore biome (tag {@link #AVOID}) the structure doesn't list as its own. */
    public static boolean badBiome(Holder<Biome> b, Predicate<Holder<Biome>> valid) {
        return b.is(AVOID) && !valid.test(b);
    }

    /** The widest footprint (x or z) of any start piece the pool can draw, at least 8. */
    public static int footprint(Structure.GenerationContext c, StructureTemplatePool pool) {
        Integer known = FOOTPRINT.get(pool);
        if (known != null) return known;
        int w = 8;
        for (StructurePoolElement e : pool.getShuffledTemplates(RandomSource.create(0))) {
            try {
                var s = e.getSize(c.structureTemplateManager(), Rotation.NONE);
                w = Math.max(w, Math.max(s.getX(), s.getZ()));
            } catch (RuntimeException ignored) {
                // an element with no template (empty, feature): no footprint of its own
            }
        }
        FOOTPRINT.put(pool, w);
        return w;
    }

    /** Forgets every footprint, when a server stops. */
    static void clear() {
        FOOTPRINT.clear();
    }

    /** True when the ground round (cx, cz), half-width h, suits a surface structure. */
    public static boolean ok(Structure.GenerationContext c, int cx, int cz, int h) {
        ChunkGenerator g = c.chunkGenerator();
        Predicate<Holder<Biome>> valid = c.validBiome();
        int wet = 0, lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE, limit = Math.max(6, Math.min(16, h * 2 / 3));
        boolean waterHome = false;
        for (int i : ORDER) {
            int x = cx + (i % 3 - 1) * h, z = cz + (i / 3 - 1) * h;
            int surf = Heights.at(g, x, z, Heightmap.Types.WORLD_SURFACE_WG, c.heightAccessor(), c.randomState());
            int floor = Heights.at(g, x, z, Heightmap.Types.OCEAN_FLOOR_WG, c.heightAccessor(), c.randomState());
            Holder<Biome> b = g.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(floor),
                    QuartPos.fromBlock(z), c.randomState().sampler());
            if (i == 4 && !valid.test(b)) return false;   // the game would turn it down next anyway
            if (badBiome(b, valid)) return false;
            if (surf > floor) {
                boolean home = valid.test(b) && (b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_RIVER));
                if (i == 4) waterHome = home;
                if (!home && (i == 4 || ++wet > 1)) return false;
            }
            lo = Math.min(lo, floor);
            hi = Math.max(hi, floor);
            if (!waterHome && hi - lo > limit) return false;
        }
        return true;
    }
}
