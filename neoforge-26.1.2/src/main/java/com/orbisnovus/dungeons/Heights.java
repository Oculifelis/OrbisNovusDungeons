package com.orbisnovus.dungeons;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Surface and ocean-floor heights from the noise, cached per world. Every structure set samples the same chunk
 * corners, so each column is worked out once instead of once per structure and candidate.
 */
final class Heights {
    private static final int MAX = 1 << 16;
    private static final Map<RandomState, Map<Long, Long>> CACHE = new WeakHashMap<>();

    private Heights() {}

    /** Height of {@code type} at the column; the two worldgen heightmaps come from the cache. */
    static int at(ChunkGenerator g, int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState rs) {
        if (type == Heightmap.Types.WORLD_SURFACE_WG) return (int) (column(g, x, z, level, rs) >> 32);
        if (type == Heightmap.Types.OCEAN_FLOOR_WG) return (int) column(g, x, z, level, rs);
        return g.getBaseHeight(x, z, type, level, rs);
    }

    /**
     * Height of {@code type} in the world being placed into. A finished chunk (a structure placed by command into
     * loaded ground) keeps no worldgen heightmaps, so the two worldgen types read their finished counterparts there.
     */
    static int placed(WorldGenLevel level, Heightmap.Types type, int x, int z) {
        if (level.getChunk(x >> 4, z >> 4) instanceof LevelChunk) {
            if (type == Heightmap.Types.WORLD_SURFACE_WG) type = Heightmap.Types.WORLD_SURFACE;
            else if (type == Heightmap.Types.OCEAN_FLOOR_WG) type = Heightmap.Types.OCEAN_FLOOR;
        }
        return level.getHeight(type, x, z);
    }

    private static long column(ChunkGenerator g, int x, int z, LevelHeightAccessor level, RandomState rs) {
        long key = ((long) x << 32) ^ (z & 0xffffffffL);
        Map<Long, Long> m;
        synchronized (CACHE) {
            m = CACHE.computeIfAbsent(rs, k -> new LinkedHashMap<>(4096, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Long> e) {
                    return size() > MAX;
                }
            });
        }
        synchronized (m) {
            Long v = m.get(key);
            if (v != null) return v;
        }
        int surf = g.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, rs);
        int floor = g.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
        long v = ((long) surf << 32) | (floor & 0xffffffffL);
        synchronized (m) {
            m.put(key, v);
        }
        return v;
    }
}
