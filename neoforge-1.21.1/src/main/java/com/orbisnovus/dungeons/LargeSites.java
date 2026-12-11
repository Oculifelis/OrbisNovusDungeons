package com.orbisnovus.dungeons;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;

/**
 * Dungeons bigger than the game's jigsaw limits (depth 20, 128 blocks from the start, and a start reaches only the
 * chunks within 8 of its own). The world is cut into square cells; a cell holds at most one site. The site's layout
 * is made once, the first time any chunk of the cell asks, and every chunk then starts only the pieces whose corner
 * lies in it, so no start reaches far. The method follows LargeStructLib by rebbyIf (GPL-3), written anew here: the
 * layout is keyed by world seed, structure and cell, and the cache is a bounded LRU.
 *
 * Use it with a structure set that asks every chunk ({@code random_spread}, spacing 1, separation 0).
 *
 * <pre>"large": {"cell": 40, "chance": 0.125, "salt": 7}</pre>
 */
final class LargeSites {
    /** cell size in chunks, the chance a cell holds a site, and a salt so two structures don't share sites */
    record Large(int cell, float chance, int salt) {
        static final Codec<Large> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.intRange(4, 128).optionalFieldOf("cell", 40).forGetter(Large::cell),
                Codec.floatRange(0, 1).optionalFieldOf("chance", 1f).forGetter(Large::chance),
                Codec.INT.optionalFieldOf("salt", 0).forGetter(Large::salt)
        ).apply(i, Large::new));
    }

    /** a site's pieces by the chunk that starts them; the start piece's chunk keeps it first, with its entrance */
    record Layout(BlockPos center, Map<Long, List<StructurePiece>> byChunk) {
        static final Layout NONE = new Layout(BlockPos.ZERO, Map.of());
    }

    /** a piece that must start from the same chunk as another, after it (a tunnel carving into a room) */
    interface Anchored {
        StructurePiece anchor();
    }

    /** the generator tells dimensions (and worlds) apart; the cache is cleared when a server stops */
    private record Key(long seed, Structure structure, ChunkGenerator generator, int cx, int cz) {
    }

    private static final class Slot {
        private Layout layout;
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int STRIPES = 16;
    private static final int MAX = 256;   // per stripe, 4096 in all; 33+ huge kinds share it, an empty cell is one small entry
    @SuppressWarnings("unchecked")
    private static final Map<Key, Slot>[] CACHE = new Map[STRIPES];

    static {
        for (int i = 0; i < STRIPES; i++) {
            CACHE[i] = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Key, Slot> eldest) {
                    return size() > MAX;
                }
            };
        }
    }

    /** Drops every cached layout (a stopped server or unloaded level lets its templates go). */
    static void clear() {
        for (Map<Key, Slot> stripe : CACHE) {
            synchronized (stripe) {
                stripe.clear();
            }
        }
    }

    private LargeSites() {
    }

    /**
     * This chunk's share of its cell's site, or empty. {@code place} lays the whole site out from a context at the
     * site's middle chunk (seeded by it, so any chunk asking gets the same layout); {@code maxDistChunks} keeps the
     * site inside its cell.
     */
    static Optional<Structure.GenerationStub> chunkShare(Structure structure, Structure.GenerationContext ctx, Large large,
                                                        int maxDistChunks,
                                                        Function<Structure.GenerationContext, Optional<Structure.GenerationStub>> place) {
        ChunkPos chunk = ctx.chunkPos();
        int cx = Math.floorDiv(chunk.x, large.cell()), cz = Math.floorDiv(chunk.z, large.cell());
        Key key = new Key(ctx.seed(), structure, ctx.chunkGenerator(), cx, cz);
        Map<Key, Slot> stripe = CACHE[Math.floorMod(key.hashCode(), STRIPES)];
        Slot slot;
        synchronized (stripe) {
            slot = stripe.computeIfAbsent(key, k -> new Slot());
        }
        Layout layout;
        synchronized (slot) {
            if (slot.layout == null) slot.layout = layOut(structure, ctx, large, maxDistChunks, cx, cz, place);
            layout = slot.layout;
        }
        List<StructurePiece> mine = layout.byChunk().get(chunk.toLong());
        if (mine == null || mine.isEmpty()) return Optional.empty();
        return Optional.of(new Structure.GenerationStub(layout.center(), builder -> mine.forEach(builder::addPiece)));
    }

    private static Layout layOut(Structure structure, Structure.GenerationContext ctx, Large large, int maxDistChunks, int cx, int cz,
                                 Function<Structure.GenerationContext, Optional<Structure.GenerationStub>> place) {
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(0L));
        r.setLargeFeatureWithSalt(ctx.seed(), cx, cz, large.salt());
        if (r.nextFloat() >= large.chance()) return Layout.NONE;
        int pad = Math.min(large.cell() / 2 - 1, maxDistChunks + 1);
        int span = Math.max(1, large.cell() - 2 * pad);
        ChunkPos mid = new ChunkPos(cx * large.cell() + pad + r.nextInt(span), cz * large.cell() + pad + r.nextInt(span));
        Structure.GenerationContext at = new Structure.GenerationContext(ctx.registryAccess(), ctx.chunkGenerator(),
                ctx.biomeSource(), ctx.randomState(), ctx.structureTemplateManager(), ctx.seed(), mid,
                ctx.heightAccessor(), ctx.validBiome());
        long t0 = System.nanoTime();
        Optional<Structure.GenerationStub> stub = place.apply(at);
        if (stub.isEmpty()) return Layout.NONE;
        BlockPos center = stub.get().position();
        // the game checks the biome where each chunk's stub stands: they all stand at the site's middle, so a site
        // is kept or dropped whole. Check it here too, so a dropped site costs no pieces.
        if (!ctx.validBiome().test(ctx.chunkGenerator().getBiomeSource().getNoiseBiome(QuartPos.fromBlock(center.getX()),
                QuartPos.fromBlock(center.getY()), QuartPos.fromBlock(center.getZ()), ctx.randomState().sampler()))) {
            return Layout.NONE;
        }
        List<StructurePiece> pieces = stub.get().getPiecesBuilder().build().pieces();
        if (pieces.isEmpty()) return Layout.NONE;
        Map<Long, List<StructurePiece>> byChunk = new LinkedHashMap<>();
        long home = corner(pieces.get(0));
        for (StructurePiece p : pieces) {
            boolean entrance = p instanceof PoolElementStructurePiece pe && pe.getElement().toString().contains("/entrance");
            StructurePiece a = p instanceof Anchored an ? an.anchor() : null;
            byChunk.computeIfAbsent(entrance ? home : a != null ? corner(a) : corner(p), k -> new ArrayList<>()).add(p);
        }
        LOGGER.debug("Large site {} at {} {}: {} pieces over {} chunks, laid out in {} ms", ctx.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(structure),
                center.getX(), center.getZ(), pieces.size(), byChunk.size(), (System.nanoTime() - t0) / 1_000_000);
        return new Layout(center, byChunk);
    }

    private static long corner(StructurePiece p) {
        return ChunkPos.asLong(SectionPos.blockToSectionCoord(p.getBoundingBox().minX()),
                SectionPos.blockToSectionCoord(p.getBoundingBox().minZ()));
    }
}
