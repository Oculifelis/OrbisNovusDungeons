package com.orbisnovus.dungeons;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.fml.ModList;
import javax.annotation.Nullable;

/**
 * {@code orbisnovus_dungeons:block_swap}: swaps a template's vanilla blocks for a building mod's when that mod is
 * loaded. {@code sets} is an ordered list of {@code {"requires": modid, "swap": {from: to}}}; the first set whose mod
 * is loaded and on in the config (castle_block_swaps, mod_sets, disabled_sets) is used. {@code config} names the
 * switch that gates the processor: "castle_block_swaps" (the default, castles) or "mod_sets" (the dungeons' block
 * library, one processor per material). With {@code "whole": true} a set counts only when every block it names
 * exists, so another version of the mod that lacks one leaves the material vanilla instead of half swapped. A key
 * matches a block id exactly, or as a prefix followed by a shape suffix (s, _stairs, _slab, _wall, _fence,
 * _fence_gate), so stairs and slabs follow their block. Only targets that exist are used; the block's matching properties carry over.
 * <p>With {@code "mode": "random"} every usable set is a candidate instead, drawn by its {@code weight} (default 1),
 * once per structure: the draw is seeded by the world seed, the structure's start chunk and the processor's own
 * blocks, so one structure is consistent inside and the same world rebuilds it the same, while the next structure of
 * the same kind draws again. A set whose {@code requires} is "minecraft" with an empty swap keeps the vanilla block.
 * {@code mix} (0 to 1) blends a second draw in: that share of the structure's positions, picked by position, takes
 * the second pick instead, so one material shows two blocks.
 */
public class BlockSwap extends StructureProcessor {
    public record Set(String requires, Map<String, String> swap, float weight) {
        public static final Codec<Set> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("requires").forGetter(Set::requires),
                Codec.unboundedMap(Codec.STRING, Codec.STRING).fieldOf("swap").forGetter(Set::swap),
                Codec.FLOAT.optionalFieldOf("weight", 1.0f).forGetter(Set::weight)
        ).apply(i, Set::new));
    }

    public static final MapCodec<BlockSwap> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Set.CODEC.listOf().fieldOf("sets").forGetter(b -> b.sets),
            Codec.STRING.optionalFieldOf("config", "castle_block_swaps").forGetter(b -> b.config),
            Codec.BOOL.optionalFieldOf("whole", false).forGetter(b -> b.whole),
            Codec.STRING.optionalFieldOf("mode", "first").forGetter(b -> b.mode),
            Codec.FLOAT.optionalFieldOf("mix", 0f).forGetter(b -> b.mix)
    ).apply(i, BlockSwap::new));
    private static final List<String> SUFFIXES = List.of("", "s", "_stairs", "_slab", "_wall", "_fence", "_fence_gate");
    private final List<Set> sets;
    private final String config;
    private final boolean whole;
    private final String mode;
    private final float mix;
    /** A usable set's map, its keys longest first, and its weight. */
    private record Active(@Nullable Map<String, String> swap, List<String> keys, float weight) {
    }

    private static final Active NONE = new Active(null, List.of(), 0f);
    /** The usable sets, in order; worked out once, on first use (the config and mods are loaded by then). */
    private volatile @Nullable List<Active> usable;
    /** the config generation {@link #usable} was worked out for; a config reload works it out again */
    private volatile int usableGen = -1;
    /** world, dimension, the block's chunk and the piece's chunk: the structure start lookup runs once for each */
    private record SeedKey(long world, @Nullable Object dimension, long chunk, long piece) {
    }

    private final Map<SeedKey, Long> seeds = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<SeedKey, Long> e) {
            return size() > 256;
        }
    };
    private final long salt;

    public BlockSwap(List<Set> sets, String config, boolean whole, String mode, float mix) {
        this.sets = sets;
        this.config = config;
        this.whole = whole;
        this.mode = mode;
        this.mix = mix;
        // the processor's own blocks, so the roles of one structure draw independently but reproducibly
        this.salt = String.join(",", new TreeSet<>(sets.isEmpty() ? java.util.Set.of() : sets.get(0).swap().keySet())).hashCode();
    }

    private List<Active> usable() {
        List<Active> u = usable;
        int gen = DungeonsConfig.generation;
        if (u == null || usableGen != gen) {
            u = new ArrayList<>();
            if ("mod_sets".equals(config) || DungeonsConfig.castleBlockSwaps()) {
                for (Set s : sets) {
                    if (ModList.get().isLoaded(s.requires()) && DungeonsConfig.setEnabled(s.requires())
                            && (!whole || s.swap().values().stream().allMatch(BlockSwap::exists))) {
                        List<String> keys = new ArrayList<>(s.swap().keySet());
                        keys.sort(Comparator.comparingInt(String::length).reversed());
                        u.add(new Active(s.swap(), keys, Math.max(0f, s.weight())));
                        if (!"random".equals(mode)) break;
                    }
                }
            }
            usable = u;
            usableGen = gen;
        }
        return u;
    }

    /** The structure's draw for this block: its main pick, or (a {@code mix} share of positions) its second pick. */
    private Active active(LevelReader level, BlockPos offset, BlockPos pos) {
        List<Active> u = usable();
        if (u.isEmpty()) return NONE;
        if (u.size() == 1 || !"random".equals(mode)) return u.get(0);
        long sd = seed(level, offset, pos);
        if (mix > 0f && (mix(sd ^ pos.asLong()) >>> 40) < (long) (mix * (1L << 24))) {
            return draw(u, sd ^ salt ^ 0x5DEECE66DL);
        }
        return draw(u, sd ^ salt);
    }

    private static Active draw(List<Active> u, long seed) {
        float total = 0f;
        for (Active a : u) total += a.weight();
        if (total <= 0f) return u.get(0);
        float r = new Random(seed).nextFloat() * total;
        for (Active a : u) {
            r -= a.weight();
            if (r < 0f) return a;
        }
        return u.get(u.size() - 1);
    }

    /** The world seed mixed with the start chunk of the structure this block belongs to (of the Orbis structures
     * referenced in the block's chunk, the one starting nearest the piece, so a mineshaft or another mod's structure
     * crossing the chunk can't change a dungeon's palette). */
    private long seed(LevelReader level, BlockPos offset, BlockPos pos) {
        long chunk = ((long) (pos.getZ() >> 4) << 32) | ((pos.getX() >> 4) & 0xffffffffL);
        long world = level instanceof WorldGenLevel w ? w.getSeed() : 0L;
        int ox = offset.getX() >> 4, oz = offset.getZ() >> 4;
        long start = ((long) oz << 32) | (ox & 0xffffffffL);
        Object dim = null;
        try {
            if (level instanceof WorldGenLevel w) dim = w.getLevel().dimension();
        } catch (RuntimeException ignored) {
            // a level with no server level behind it: seed and chunks alone
        }
        SeedKey key = new SeedKey(world, dim, chunk, start);
        Long known;
        synchronized (seeds) {
            known = seeds.get(key);
        }
        if (known != null) return known;
        try {
            ChunkAccess c = level.getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.STRUCTURE_REFERENCES, false);
            if (c != null) {
                var structures = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
                long best = Long.MAX_VALUE;
                for (var e : c.getAllReferences().entrySet()) {
                    ResourceLocation id = structures.getKey(e.getKey());
                    if (id == null || !id.getNamespace().startsWith("orbisnovus")) continue;
                    for (long ref : e.getValue()) {   // ChunkPos.asLong: x low, z high
                        long dx = (int) ref - ox, dz = (int) (ref >> 32) - oz;
                        if (dx * dx + dz * dz < best) {
                            best = dx * dx + dz * dz;
                            start = ref;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // outside the generating region: the piece's own chunk stands in
        }
        long s = mix(world ^ mix(start));
        synchronized (seeds) {
            seeds.put(key, s);
        }
        return s;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private @Nullable String target(Active a, String id) {
        if (a.swap() == null) return null;
        String to = a.swap().get(id);
        if (to != null) return to;
        for (String k : a.keys()) {
            if (id.startsWith(k) && SUFFIXES.contains(id.substring(k.length()))) {
                return a.swap().get(k) + id.substring(k.length());
            }
        }
        return null;
    }

    @Override
    public @Nullable StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos offset,
            BlockPos pos, StructureTemplate.StructureBlockInfo original, StructureTemplate.StructureBlockInfo current,
            StructurePlaceSettings settings) {
        if (current == null) return null;
        String t = target(active(level, offset, pos), BuiltInRegistries.BLOCK.getKey(current.state().getBlock()).toString());
        if (t == null) return current;
        ResourceLocation to = ResourceLocation.tryParse(t);
        if (to == null || !BuiltInRegistries.BLOCK.containsKey(to)) return current;
        BlockState st = BuiltInRegistries.BLOCK.get(to).defaultBlockState();
        for (Property<?> p : current.state().getProperties()) {
            st = copy(current.state(), st, p);
        }
        return new StructureTemplate.StructureBlockInfo(current.pos(), st, current.nbt());
    }

    private static boolean exists(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl != null && BuiltInRegistries.BLOCK.containsKey(rl);
    }

    private static <T extends Comparable<T>> BlockState copy(BlockState from, BlockState to, Property<T> p) {
        Property<?> q = to.getBlock().getStateDefinition().getProperty(p.getName());
        if (q == null) return to;
        return q.getValue(p.getName(from.getValue(p))).map(v -> setRaw(to, q, v)).orElse(to);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState setRaw(BlockState st, Property q, Object v) {
        return st.setValue(q, (Comparable) v);
    }

    @Override
    protected StructureProcessorType<?> getType() {
        return OrbisNovusDungeons.BLOCK_SWAP.get();
    }
}
