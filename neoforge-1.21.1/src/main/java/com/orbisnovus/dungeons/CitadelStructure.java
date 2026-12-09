package com.orbisnovus.dungeons;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;

/**
 * {@code orbisnovus_dungeons:citadel}: a whole tier 3 citadel, created offline and cut into 16 x 16 column
 * templates, one per chunk ({@code <prefix><tx>_<tz>}), placed by {@link CitadelPiece}. The structure starts in the
 * middle chunk, so a citadel spans at most 17 chunks (the game links a structure only to chunks within 8 of its
 * start). It goes where the ground is dry and fairly even, set so the median ground round it meets the citadel's
 * edge row ({@code edge}); {@code processors} (the block swaps) run on every piece; per column {@code ground} (template row) and {@code apron} (0 in the citadel's footprint,
 * else the distance to it) tell each piece where to clear, fill and bank the world's ground. Written by
 * {@code python -m worldforge modgen --mod citadels}.
 */
public class CitadelStructure extends Structure {
    public record Variant(String set, String prefix, int tiles, int height, int edge, int band, String ground,
                          String apron, BlockState fill) {
        public static final Codec<Variant> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.optionalFieldOf("set", "vanilla").forGetter(Variant::set),
                Codec.STRING.fieldOf("prefix").forGetter(Variant::prefix),
                Codec.intRange(1, 17).fieldOf("tiles").forGetter(Variant::tiles),
                Codec.intRange(1, 384).fieldOf("height").forGetter(Variant::height),
                Codec.intRange(0, 254).fieldOf("edge").forGetter(Variant::edge),
                Codec.intRange(0, 255).fieldOf("band").forGetter(Variant::band),
                Codec.STRING.fieldOf("ground").forGetter(Variant::ground),
                Codec.STRING.fieldOf("apron").forGetter(Variant::apron),
                BlockState.CODEC.fieldOf("fill").forGetter(Variant::fill)
        ).apply(i, Variant::new));
    }

    public static final MapCodec<CitadelStructure> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            settingsCodec(i),
            Variant.CODEC.listOf().fieldOf("variants").forGetter(s -> s.variants),
            StructureProcessorType.SINGLE_CODEC.listOf().optionalFieldOf("processors", List.of()).forGetter(s -> s.processors)
    ).apply(i, CitadelStructure::new));

    /** the site test: most wet samples (of 81), and how many samples at each end of the height spread are let off; the
     *  spread itself may reach about 32 blocks (band * 16 / 23, was band / 2, about 23) */
    private static final int WET = 6, STEEP = 8;
    private final List<Variant> variants;
    private final List<StructureProcessor> processors;

    public CitadelStructure(StructureSettings settings, List<Variant> variants, List<StructureProcessor> processors) {
        super(settings);
        this.variants = variants;
        this.processors = processors;
    }

    public List<StructureProcessor> processors() {
        return processors;
    }

    @Override
    public Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (!DungeonsConfig.citadels()) return Optional.empty();
        List<Variant> usable = variants.stream().filter(v -> DungeonsConfig.setEnabled(v.set())).toList();
        if (usable.isEmpty()) return Optional.empty();
        Variant v = usable.get(context.random().nextInt(usable.size()));
        int span = v.tiles() * 16;
        ChunkPos chunk = context.chunkPos();
        int x0 = chunk.getMinBlockX() - (v.tiles() / 2) * 16, z0 = chunk.getMinBlockZ() - (v.tiles() / 2) * 16;
        // the game checks the biome only after this; checking it here first spares the 162 height samples below on
        // the many spots it would turn down anyway (a locate over a big modded biome set was too slow without it)
        int cx = chunk.getMiddleBlockX(), cz = chunk.getMiddleBlockZ();
        int cy = Heights.at(context.chunkGenerator(), cx, cz, Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState());
        if (!context.validBiome().test(context.chunkGenerator().getBiomeSource().getNoiseBiome(
                QuartPos.fromBlock(cx), QuartPos.fromBlock(cy), QuartPos.fromBlock(cz), context.randomState().sampler()))) {
            return Optional.empty();
        }
        // the ground over the box: dry, and even enough for the apron to bank or cut it to the citadel's edge (the
        // piece carries the citadel's foundations down where the ground falls away); the 3x3 corners and middles
        // first, so steep or flooded ground (most of a mountain world) is turned down on 18 height samples instead
        // of 162
        int[] hs = new int[81];
        int wet = 0, n = 0, limit = Math.max(8, v.band() * 16 / 23), lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < 81; i++) {
                if ((i % 9 % 4 == 0 && i / 9 % 4 == 0) != (pass == 0)) continue;
                int x = x0 + (i % 9) * (span - 1) / 8, z = z0 + (i / 9) * (span - 1) / 8;
                int surf = Heights.at(context.chunkGenerator(), x, z, Heightmap.Types.WORLD_SURFACE_WG, context.heightAccessor(), context.randomState());
                int floor = Heights.at(context.chunkGenerator(), x, z, Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState());
                // no edge middle or centre in a river, sea, beach or swamp: the apron would bank the ground up out of
                // it; the box's corners lie well outside the walls, so water there is fine
                if (pass == 0 && i != 0 && i != 8 && i != 72 && i != 80 && SiteCheck.badBiome(context.chunkGenerator().getBiomeSource().getNoiseBiome(QuartPos.fromBlock(x),
                        QuartPos.fromBlock(floor), QuartPos.fromBlock(z), context.randomState().sampler()), context.validBiome())) {
                    return Optional.empty();
                }
                if (surf > floor) wet++;
                hs[n++] = floor - 1;
            }
            if (pass == 0) {
                for (int k = 0; k < n; k++) {
                    lo = Math.min(lo, hs[k]);
                    hi = Math.max(hi, hs[k]);
                }
                if (wet > 2 || hi - lo > 2 * limit) return Optional.empty();
            }
        }
        Arrays.sort(hs);
        // a few ponds inside a citadel's walls are fine, and the 8 highest and lowest of the 81 samples may lie off the
        // main ground; the piece banks, cuts or founds the rest
        if (wet > WET || hs[80 - STEEP] - hs[STEEP] > limit) return Optional.empty();
        int ground = hs[40];
        int y0 = ground - v.edge();
        if (y0 < context.heightAccessor().getMinBuildHeight() + 8 || y0 + v.height() > context.heightAccessor().getMaxBuildHeight() - 3) {
            return Optional.empty();
        }
        ResourceLocation id = context.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(this);
        byte[] g = Base64.getDecoder().decode(v.ground()), a = Base64.getDecoder().decode(v.apron());
        return Optional.of(new GenerationStub(new BlockPos(chunk.getMiddleBlockX(), ground, chunk.getMiddleBlockZ()), builder -> {
            for (int tx = 0; tx < v.tiles(); tx++) {
                for (int tz = 0; tz < v.tiles(); tz++) {
                    byte[] pg = new byte[256], pa = new byte[256];
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            int x = tx * 16 + lx, z = tz * 16 + lz;
                            if (x >= span || z >= span) continue;
                            pg[lz * 16 + lx] = g[z * span + x];
                            pa[lz * 16 + lx] = a[z * span + x];
                        }
                    }
                    builder.addPiece(new CitadelPiece(context.structureTemplateManager(),
                            ResourceLocation.parse(v.prefix() + tx + "_" + tz), new BlockPos(x0 + tx * 16, y0, z0 + tz * 16),
                            pg, pa, v.fill(), id, processors));
                }
            }
        }));
    }

    @Override
    public StructureType<?> type() {
        return OrbisNovusDungeons.CITADEL.get();
    }
}
