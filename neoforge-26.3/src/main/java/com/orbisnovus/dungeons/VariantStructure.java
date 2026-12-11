package com.orbisnovus.dungeons;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.neoforged.fml.ModList;

/**
 * {@code orbisnovus_dungeons:variants}: a jigsaw structure with several start pools, one per block set. At each spot
 * it picks one of the sets that can be used here by weight: a set is usable when every mod in its {@code requires}
 * is loaded and the config doesn't switch it off. So a dungeon type keeps its frequency, and installed mods only add
 * looks. Same fields as {@code minecraft:jigsaw} otherwise, minus start_pool:
 *
 * <pre>"variants": [{"set": "vanilla", "start_pool": "orbisnovus_dungeons:crypt/start", "weight": 2},
 *              {"set": "twilightforest", "start_pool": "orbisnovus_dungeons:crypt_twilightforest/start",
 *               "requires": ["twilightforest"]}]</pre>
 *
 * A variant may set its own jigsaw {@code size} and {@code max_distance_from_center}, so one structure can come in
 * several sizes (small, medium, large dungeons from the same pieces).
 *
 * A mod set may list the modded {@code blocks} its pieces use; it is used only where all of them exist (another
 * version of that mod may lack some), so the vanilla set stands in rather than pieces with holes.
 *
 * An optional {@code site} sets the structure on its ground instead of the game's terrain adaptation (use it with
 * {@code "terrain_adaptation": "none"}): the start piece's bottom layer is carried down to solid ground, and round the
 * start piece the terrain is shaped over {@code apron} blocks: on the low side a stone footing that steps out and
 * down, then an earth bank down to the old ground; on the high side a cut that climbs one block per block. The start
 * piece's walkable ground row is {@code ground} blocks above its bottom.
 *
 * <pre>"site": {"ground": 6, "apron": 14, "footing": [{"Name": "minecraft:cobblestone"}]}</pre>
 *
 * A variant's optional {@code entrance} marks the dungeon on the surface with a small building over its stair or
 * shaft (see {@link Entrances}).
 *
 * An optional {@code orbis_biomes} names biomes that count only in an Orbis Novus world (its terrain engine makes
 * the overworld). The structure's {@code biomes} must list them too. So the Alien Temple can stand in the alien
 * styles' crimson and warped forests without ever going in the Nether.
 */
public class VariantStructure extends Structure {
    public record Variant(String set, Holder<StructureTemplatePool> startPool, int weight, List<String> requires,
                          List<String> blocks, Optional<Integer> size, Optional<JigsawStructure.MaxDistance> maxDistance,
                          List<PoolAliasBinding> poolAliases, Optional<Entrances.Entrance> entrance) {
        public static final Codec<Variant> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.optionalFieldOf("set", "vanilla").forGetter(Variant::set),
                StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(Variant::startPool),
                Codec.intRange(1, 1000).optionalFieldOf("weight", 1).forGetter(Variant::weight),
                Codec.STRING.listOf().optionalFieldOf("requires", List.of()).forGetter(Variant::requires),
                Codec.STRING.listOf().optionalFieldOf("blocks", List.of()).forGetter(Variant::blocks),
                Codec.intRange(0, MAX_LARGE_DEPTH).optionalFieldOf("size").forGetter(Variant::size),
                MAX_DISTANCE.optionalFieldOf("max_distance_from_center").forGetter(Variant::maxDistance),
                PoolAliasBinding.CODEC.listOf().optionalFieldOf("pool_aliases", List.of()).forGetter(Variant::poolAliases),
                Entrances.Entrance.CODEC.optionalFieldOf("entrance").forGetter(Variant::entrance)
        ).apply(i, Variant::new));

        boolean usable() {
            return DungeonsConfig.setEnabled(set) && requires.stream().allMatch(ModList.get()::isLoaded)
                    && blocks.stream().allMatch(Variant::exists);
        }

        /** A mod set's pieces were made for one version of that mod; another version may lack some of its blocks. */
        private static boolean exists(String id) {
            Identifier rl = Identifier.tryParse(id);
            return rl != null && BuiltInRegistries.BLOCK.containsKey(rl);
        }
    }

    public record Site(int ground, int apron, List<BlockState> footing) {
        public static final Codec<Site> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.intRange(0, 64).fieldOf("ground").forGetter(Site::ground),
                Codec.intRange(0, 32).optionalFieldOf("apron", 14).forGetter(Site::apron),
                BlockState.CODEC.listOf().optionalFieldOf("footing", List.of()).forGetter(Site::footing)
        ).apply(i, Site::new));
    }

    /** one level of a megadungeon: a jigsaw of its own, its floor {@code depth} blocks under the ground at the shaft */
    public record Wing(Holder<StructureTemplatePool> startPool, int size, int depth, List<PoolAliasBinding> poolAliases) {
        public static final Codec<Wing> CODEC = RecordCodecBuilder.create(i -> i.group(
                StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(Wing::startPool),
                Codec.intRange(0, MAX_LARGE_DEPTH).optionalFieldOf("size", 20).forGetter(Wing::size),
                Codec.intRange(4, 200).fieldOf("depth").forGetter(Wing::depth),
                PoolAliasBinding.CODEC.listOf().optionalFieldOf("pool_aliases", List.of()).forGetter(Wing::poolAliases)
        ).apply(i, Wing::new));
    }

    /**
     * A megadungeon: up to four wings out along the four ways from a central shaft, {@code spoke} blocks out, each a
     * level deeper than the last, joined to the shaft by a tunnel at its own floor. Needs "large" with a cell wide enough
     * for spoke plus max_distance_from_center on both sides.
     *
     * <pre>"mega": {"spoke": 288, "shaft": 4, "wall": {"Name": "minecraft:deepslate_bricks"}, "floor": {...},
     *          "wings": [{"start_pool": "orbisnovus_dungeons:crypt/start", "size": 20, "depth": 20}, ...]}</pre>
     *
     * {@code "layout": "quarters"} sets the wings at the corners of a square instead, {@code spoke} out on both axes, with
     * no shaft: a stair runs from the surface down into the first wing, and a sloping tunnel from each wing down into
     * the next, so the levels are one route round the square.
     */
    public record Mega(List<Wing> wings, int spoke, int shaft, BlockState wall, BlockState floor, String layout) {
        public static final Codec<Mega> CODEC = RecordCodecBuilder.create(i -> i.group(
                Wing.CODEC.listOf().fieldOf("wings").forGetter(Mega::wings),
                Codec.intRange(32, 1024).optionalFieldOf("spoke", 288).forGetter(Mega::spoke),
                Codec.intRange(2, 8).optionalFieldOf("shaft", 4).forGetter(Mega::shaft),
                BlockState.CODEC.optionalFieldOf("wall", Blocks.STONE_BRICKS.defaultBlockState()).forGetter(Mega::wall),
                BlockState.CODEC.optionalFieldOf("floor", Blocks.STONE_BRICKS.defaultBlockState()).forGetter(Mega::floor),
                Codec.STRING.validate(l -> l.equals("hub") || l.equals("quarters") ? com.mojang.serialization.DataResult.success(l)
                        : com.mojang.serialization.DataResult.error(() -> "layout is hub or quarters"))
                        .optionalFieldOf("layout", "hub").forGetter(Mega::layout)
        ).apply(i, Mega::new));
    }

    /**
     * A dungeon under the building: when the start piece holds a jigsaw named {@code marker} (one that links to
     * nothing, set in a well), a whole jigsaw of {@code start_pool} is laid out under it, its first room centred under
     * the marker at least {@code depth} below it and clear of the building, and a ladder well (MegaPiece.well) runs from
     * that room up through the marker. A start piece without the marker gets no dungeon. {@code distance} keeps the
     * dungeon inside the chunks the start reaches.
     *
     * <pre>"below": {"start_pool": "orbisnovus_dungeons:crypt/start", "size": 7, "pool_aliases": [...], "depth": 24,
     *           "wall": {"Name": "minecraft:stone_bricks"}, "floor": {...}}</pre>
     */
    public record Below(Holder<StructureTemplatePool> startPool, int size, List<PoolAliasBinding> poolAliases, int depth,
                        int distance, Identifier marker, BlockState wall, BlockState floor) {
        public static final Codec<Below> CODEC = RecordCodecBuilder.create(i -> i.group(
                StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter(Below::startPool),
                Codec.intRange(1, 20).optionalFieldOf("size", 7).forGetter(Below::size),
                PoolAliasBinding.CODEC.listOf().optionalFieldOf("pool_aliases", List.of()).forGetter(Below::poolAliases),
                Codec.intRange(8, 128).optionalFieldOf("depth", 24).forGetter(Below::depth),
                Codec.intRange(16, 96).optionalFieldOf("distance", 48).forGetter(Below::distance),
                Identifier.CODEC.optionalFieldOf("marker", Identifier.parse("orbisnovus_castles:below")).forGetter(Below::marker),
                BlockState.CODEC.optionalFieldOf("wall", Blocks.STONE_BRICKS.defaultBlockState()).forGetter(Below::wall),
                BlockState.CODEC.optionalFieldOf("floor", Blocks.STONE_BRICKS.defaultBlockState()).forGetter(Below::floor)
        ).apply(i, Below::new));
    }

    /** one megadungeon plan, or a list of them for each site to pick one from */
    static final Codec<List<Mega>> MEGAS = Codec.withAlternative(Mega.CODEC.listOf(1, 8), Mega.CODEC.xmap(List::of, l -> l.get(0)));

    /** depth and reach the large path allows (LargeSites); without "large" the game's own 20 and 128 hold */
    static final int MAX_LARGE_DEPTH = 64, MAX_LARGE_DISTANCE = 512;
    static final Codec<JigsawStructure.MaxDistance> MAX_DISTANCE = Codec.withAlternative(JigsawStructure.MaxDistance.CODEC,
            Codec.intRange(1, MAX_LARGE_DISTANCE).xmap(JigsawStructure.MaxDistance::new, JigsawStructure.MaxDistance::horizontal));

    public static final MapCodec<VariantStructure> CODEC = RecordCodecBuilder.<VariantStructure>mapCodec(i -> i.group(
            settingsCodec(i),
            Variant.CODEC.listOf().fieldOf("variants").forGetter(s -> s.variants),
            Codec.intRange(0, MAX_LARGE_DEPTH).fieldOf("size").forGetter(s -> s.maxDepth),
            HeightProvider.CODEC.fieldOf("start_height").forGetter(s -> s.startHeight),
            Heightmap.Types.CODEC.optionalFieldOf("project_start_to_heightmap").forGetter(s -> s.projectStartToHeightmap),
            MAX_DISTANCE.fieldOf("max_distance_from_center").forGetter(s -> s.maxDistance),
            Site.CODEC.optionalFieldOf("site").forGetter(s -> s.site),
            Codec.BOOL.optionalFieldOf("site_check").forGetter(s -> s.siteCheck),
            Biome.LIST_CODEC.optionalFieldOf("orbis_biomes").forGetter(s -> s.orbisBiomes),
            LargeSites.Large.CODEC.optionalFieldOf("large").forGetter(s -> s.large),
            MEGAS.optionalFieldOf("mega").forGetter(s -> s.mega),
            Below.CODEC.optionalFieldOf("below").forGetter(s -> s.below),
            Codec.intRange(0, 32).optionalFieldOf("cover", 0).forGetter(s -> s.cover),
            Codec.STRING.optionalFieldOf("drain", "").forGetter(s -> s.drain)
    ).apply(i, VariantStructure::new)).validate(VariantStructure::checkLimits);

    private static com.mojang.serialization.DataResult<VariantStructure> checkLimits(VariantStructure s) {
        if (s.mega.isPresent() && s.large.isEmpty()) return com.mojang.serialization.DataResult.error(() -> "\"mega\" needs \"large\"");
        if (!s.drain.isEmpty() && !s.drain.equals("all") && !s.drain.equals("below"))
            return com.mojang.serialization.DataResult.error(() -> "\"drain\" is \"all\" or \"below\"");
        if (s.large.isPresent()) return com.mojang.serialization.DataResult.success(s);
        boolean over = s.maxDepth > 20 || s.maxDistance.horizontal() > 128 || s.variants.stream().anyMatch(v ->
                v.size.orElse(0) > 20 || v.maxDistance.map(d -> d.horizontal() > 128).orElse(false));
        return over ? com.mojang.serialization.DataResult.error(() -> "size above 20 or max_distance_from_center above 128 needs \"large\"")
                : com.mojang.serialization.DataResult.success(s);
    }

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final Identifier GIANTS_DESK = Identifier.parse("orbisnovus_wonders:giants_desk");
    private final List<Variant> variants;
    private final int maxDepth;
    private final HeightProvider startHeight;
    private final Optional<Heightmap.Types> projectStartToHeightmap;
    private final JigsawStructure.MaxDistance maxDistance;
    private final Optional<Site> site;
    private final Optional<Boolean> siteCheck;
    private final Optional<HolderSet<Biome>> orbisBiomes;
    private final Optional<LargeSites.Large> large;
    private final Optional<List<Mega>> mega;
    private final Optional<Below> below;
    /** least ground over every piece but the start; above 0 also drains and seals the pieces ({@link Bury}) */
    private final int cover;
    /** "all": drains and seals the jigsaw pieces below the ground where they stand; "below": only the dungeon under the
     *  start ({@link Bury#drain}); empty: neither */
    private final String drain;
    private static final String ORBIS_ENGINE = "com.orbisnovus.terrain.EngineChunkGenerator";
    /** whether this is the Giant's Desk, which generates only when the config turns it on; looked up once */
    private Boolean giantsDesk;

    public VariantStructure(StructureSettings settings, List<Variant> variants, int maxDepth, HeightProvider startHeight,
                            Optional<Heightmap.Types> projectStartToHeightmap, JigsawStructure.MaxDistance maxDistance,
                            Optional<Site> site, Optional<Boolean> siteCheck, Optional<HolderSet<Biome>> orbisBiomes,
                            Optional<LargeSites.Large> large, Optional<List<Mega>> mega, Optional<Below> below, int cover, String drain) {
        super(settings);
        this.cover = cover;
        this.drain = drain;
        this.variants = variants;
        this.maxDepth = maxDepth;
        this.startHeight = startHeight;
        this.projectStartToHeightmap = projectStartToHeightmap;
        this.maxDistance = maxDistance;
        this.site = site;
        this.siteCheck = siteCheck;
        this.orbisBiomes = orbisBiomes;
        this.large = large;
        this.mega = mega;
        this.below = below;
    }

    /** SiteCheck runs for surface structures that sit on the ground (projected or sited); "site_check" overrides. */
    private boolean checksSite() {
        return siteCheck.orElseGet(() -> step() == net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES
                && (projectStartToHeightmap.isPresent() || site.isPresent()));
    }

    @Override
    public Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (!DungeonsConfig.giantsDesk()) {
            if (giantsDesk == null) {
                giantsDesk = GIANTS_DESK.equals(context.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(this));
            }
            if (giantsDesk) return Optional.empty();
        }
        if (mega.isPresent() && large.isPresent()) {
            int reach = mega.get().stream().mapToInt(m -> m.spoke() + m.shaft()).max().orElse(0) + maxDistance.horizontal();
            return LargeSites.chunkShare(this, context, large.get(), (reach + 15) >> 4, this::placeMega);
        }
        if (large.isPresent()) {
            // a site bigger than a start can reach: laid out once per cell, each chunk starts its own pieces
            int reach = variants.stream().mapToInt(v -> v.maxDistance.orElse(maxDistance).horizontal()).max().orElse(maxDistance.horizontal());
            return LargeSites.chunkShare(this, context, large.get(), (reach + 15) >> 4, this::place);
        }
        return place(context);
    }

    /** one whole site at the context's chunk */
    private Optional<GenerationStub> place(GenerationContext context) {
        return layout(context).flatMap(stub -> TrialChamberSites.check(this, context, stub));
    }

    private Optional<GenerationStub> layout(GenerationContext context) {
        List<Variant> usable = variants.stream().filter(Variant::usable).toList();
        if (usable.isEmpty()) return Optional.empty();
        int pick = context.random().nextInt(usable.stream().mapToInt(Variant::weight).sum());
        Variant chosen = usable.get(usable.size() - 1);
        for (Variant v : usable) {
            pick -= v.weight;
            if (pick < 0) {
                chosen = v;
                break;
            }
        }
        ChunkPos chunk = context.chunkPos();
        int y = startHeight.sample(context.random(), new WorldGenerationContext(context.chunkGenerator(), context.heightAccessor()));
        Optional<Heightmap.Types> project = projectStartToHeightmap;
        if (site.isPresent() && project.isPresent()) {
            // a sited structure stands on the ground round it, not on the one column at its corner: sample the area
            // it can cover (any rotation), start at the median height, and skip wet or too steep spots
            // the biome at the start first, as the game checks it afterwards anyway: it spares the 162 height samples
            // below on the many spots it would turn down (structure searches such as /locate ask hundreds)
            int sx = chunk.getMinBlockX(), sz = chunk.getMinBlockZ();
            int sy = Heights.at(context.chunkGenerator(), sx, sz, Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState());
            if (!context.validBiome().test(context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(sx), QuartPos.fromBlock(sy), QuartPos.fromBlock(sz)))) {
                return Optional.empty();
            }
            int[] hs = new int[81];
            int wet = 0;
            for (int i = 0; i < 81; i++) {
                int x = chunk.getMinBlockX() + (i % 9 - 4) * 16, z = chunk.getMinBlockZ() + (i / 9 - 4) * 16;
                int surf = Heights.at(context.chunkGenerator(), x, z, Heightmap.Types.WORLD_SURFACE_WG, context.heightAccessor(), context.randomState());
                int floor = Heights.at(context.chunkGenerator(), x, z, Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState());
                if (surf - floor > 1) wet++;
                hs[i] = floor;
            }
            java.util.Arrays.sort(hs);
            if (wet > 8 || hs[72] - hs[8] > 16) return Optional.empty();
            y += hs[40];
            project = Optional.empty();
        }
        BlockPos start = new BlockPos(chunk.getMinBlockX(), y, chunk.getMinBlockZ());
        Optional<GenerationStub> stub = JigsawPlacement.addPieces(context, chosen.startPool, Optional.empty(), chosen.size.orElse(maxDepth), start,
                false, project, chosen.maxDistance.orElse(maxDistance), PoolAliasLookup.create(chosen.poolAliases, start, context.seed()), DimensionPadding.ZERO,
                LiquidSettings.APPLY_WATERLOGGING);
        if (stub.isPresent() && checksSite()) {
            // dry, even ground of its own biomes under the start piece (its middle is the stub's position)
            BlockPos at = stub.get().position();
            if (!SiteCheck.ok(context, at.getX(), at.getZ(), SiteCheck.footprint(context, chosen.startPool.value()) / 2)) {
                return Optional.empty();
            }
        }
        if (stub.isPresent() && orbisBiomes.isPresent() && !ORBIS_ENGINE.equals(context.chunkGenerator().getClass().getName())) {
            // outside an Orbis world these biomes don't count: the game checks the biome where the stub stands
            BlockPos at = stub.get().position();
            if (orbisBiomes.get().contains(context.biomeResolver().getNoiseBiome(QuartPos.fromBlock(at.getX()), QuartPos.fromBlock(at.getY()),
                    QuartPos.fromBlock(at.getZ())))) return Optional.empty();
        }
        if (stub.isPresent()) {
            // the dungeon below and the walled-up doorways are laid out only when the game keeps this start: it checks
            // the biome at the stub's position first, and a structure set with several structures asks each in turn
            GenerationStub raw = stub.get();
            stub = Optional.of(new GenerationStub(raw.position(), pb -> {
                GenerationStub s = below.isPresent() ? withBelow(context, raw, below.get()) : raw;
                List<StructurePiece> ps = new java.util.ArrayList<>(sealed(context, s).getPiecesBuilder().build().pieces());
                if (cover > 0) Bury.sink(context, ps, cover);
                ps.forEach(pb::addPiece);
            }));
        }
        if (stub.isPresent() && chosen.entrance.isPresent()) stub = Optional.of(Entrances.wrap(context, stub.get(), chosen.entrance.get(), cover));
        return stub;
    }

    /** the stub with its unjoined doorways walled up where they open onto the ground (see {@link Doorways}) */
    private GenerationStub sealed(GenerationContext context, GenerationStub stub) {
        List<StructurePiece> all = Doorways.sealed(context.structureTemplateManager(), stub.getPiecesBuilder().build().pieces(),
                below.map(Below::marker).orElse(null));
        return new GenerationStub(stub.position(), pb -> all.forEach(pb::addPiece));
    }

    /** the stub with a dungeon laid out under its start piece's marker, and the well down to it (see {@link Below}) */
    private GenerationStub withBelow(GenerationContext context, GenerationStub stub, Below b) {
        List<StructurePiece> top = stub.getPiecesBuilder().build().pieces();
        if (top.isEmpty() || !(top.get(0) instanceof PoolElementStructurePiece sp)) return stub;
        BlockPos mark = null;
        for (StructureTemplate.JigsawBlockInfo j : sp.getElement().getShuffledJigsawBlocks(context.structureTemplateManager(),
                sp.getPosition(), sp.getRotation(), RandomSource.create(0))) {
            if (b.marker().equals(j.name())) {
                mark = j.pos();
                break;
            }
        }
        if (mark == null) return stub;
        int castleMin = top.stream().mapToInt(p -> p.getBoundingBox().minY()).min().orElse(mark.getY());
        int minY = context.heightAccessor().getMinY() + 6;
        List<StructurePiece> under = jigsawAt(context, b.startPool(), b.size(), b.poolAliases(), mark.getX(), mark.getZ(),
                mark.getY() - b.depth(), new JigsawStructure.MaxDistance(b.distance()));
        if (under.isEmpty()) return stub;
        BoundingBox first = under.get(0).getBoundingBox();
        int dx = mark.getX() - (first.minX() + first.maxX()) / 2, dz = mark.getZ() - (first.minZ() + first.maxZ()) / 2;
        int high = under.stream().mapToInt(p -> p.getBoundingBox().maxY()).max().getAsInt();
        int low = under.stream().mapToInt(p -> p.getBoundingBox().minY()).min().getAsInt();
        int dy = Math.min(0, castleMin - 4 - high);   // clear of the building's base
        if (low + dy < minY) return stub;
        for (StructurePiece p : under) p.move(dx, dy, dz);
        int floorY = under.get(0).getBoundingBox().minY() + 1;
        List<StructurePiece> all = new ArrayList<>(top);
        all.addAll(under);
        all.add(MegaPiece.well(mark.getX(), mark.getZ(), floorY, mark.getY() + 1, castleMin, b.wall(), b.floor()));
        LOGGER.debug("Below {} at {} {}: {} pieces", b.startPool().unwrapKey().map(k -> k.identifier().toString()).orElse("?"),
                mark.getX(), mark.getZ(), under.size());
        return new GenerationStub(stub.position(), pb -> all.forEach(pb::addPiece));
    }

    /** a whole jigsaw of pool started from the chunk holding x, z with its start piece at y; empty if none */
    private static List<StructurePiece> jigsawAt(GenerationContext context, Holder<StructureTemplatePool> pool, int size,
                                                 List<PoolAliasBinding> aliases, int x, int z, int y, JigsawStructure.MaxDistance reach) {
        ChunkPos at = new ChunkPos(x >> 4, z >> 4);
        GenerationContext wc = new GenerationContext(context.registryAccess(), context.chunkGenerator(), context.biomeSource(), context.climateSampler(),
                context.randomState(), context.structureTemplateManager(), context.seed(), at, context.heightAccessor(), context.validBiome());
        BlockPos start = new BlockPos(at.getMinBlockX(), y, at.getMinBlockZ());
        Optional<GenerationStub> stub = JigsawPlacement.addPieces(wc, pool, Optional.empty(), size, start, false,
                Optional.empty(), reach, PoolAliasLookup.create(aliases, start, context.seed()), DimensionPadding.ZERO,
                LiquidSettings.APPLY_WATERLOGGING);
        return stub.isEmpty() ? List.of() : stub.get().getPiecesBuilder().build().pieces();
    }

    private static final int[][] WAYS = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};

    /** a whole megadungeon round the context's chunk: the wings, then the shaft and the tunnels that join them */
    private Optional<GenerationStub> placeMega(GenerationContext context) {
        Mega m = mega.get().get(context.random().nextInt(mega.get().size()));
        ChunkPos chunk = context.chunkPos();
        int cx = chunk.getMinBlockX() + 8, cz = chunk.getMinBlockZ() + 8;
        ChunkGenerator gen = context.chunkGenerator();
        int surf = Heights.at(gen, cx, cz, Heightmap.Types.WORLD_SURFACE_WG, context.heightAccessor(), context.randomState());
        int bed = Heights.at(gen, cx, cz, Heightmap.Types.OCEAN_FLOOR_WG, context.heightAccessor(), context.randomState());
        if (surf - bed > 1) return Optional.empty();   // the shaft opens on dry land
        int minY = context.heightAccessor().getMinY() + 12;
        if (m.layout().equals("quarters")) return placeQuarters(context, m, cx, cz, surf, minY);
        int r = m.shaft();
        int turn = context.random().nextInt(4);
        List<StructurePiece> wings = new ArrayList<>();
        List<MegaPiece> links = new ArrayList<>();
        List<Integer> floors = new ArrayList<>();
        for (int i = 0; i < m.wings().size() && i < 4; i++) {
            Wing w = m.wings().get(i);
            int[] way = WAYS[(turn + i) % 4];
            List<StructurePiece> pieces = wingAt(context, w, cx + way[0] * m.spoke(), cz + way[1] * m.spoke(), Math.max(minY, surf - w.depth()));
            if (pieces.isEmpty()) continue;
            StructurePiece first = pieces.get(0);
            BoundingBox box = first.getBoundingBox();
            int y = box.minY() + 1;   // the first room's floor row
            boolean alongX = way[0] != 0;
            int dir = alongX ? way[0] : way[1];
            int lat0 = alongX ? cz : cx;
            int lo = alongX ? box.minZ() : box.minX(), hi = alongX ? box.maxZ() : box.maxX();
            int latT = hi - lo >= 6 ? Math.clamp(lat0, lo + 3, hi - 3) : (lo + hi) / 2;
            int near = dir > 0 ? (alongX ? box.minX() : box.minZ()) : (alongX ? box.maxX() : box.maxZ());
            int from = (alongX ? cx : cz) + dir * (r + 1);
            int jog = near - dir * 4, end = near + dir * 3;
            if ((jog - from) * dir < 0) continue;   // the wing came back over the shaft
            run(links, alongX, from, jog, lat0, y, y, m, null);
            if (latT != lat0) run(links, !alongX, lat0, latT, jog, y, y, m, null);
            run(links, alongX, jog, end, latT, y, y, m, first);
            wings.addAll(pieces);
            floors.add(y);
        }
        if (floors.size() < 2) return Optional.empty();
        int[] levels = floors.stream().mapToInt(Integer::intValue).toArray();
        int bottom = java.util.Arrays.stream(levels).min().orElse(surf);
        if (bottom >= surf + 3) return Optional.empty();   // no room for the shaft (ground too low, as on a flat world)
        List<StructurePiece> all = new ArrayList<>();
        all.add(MegaPiece.shaft(cx, cz, r, bottom, surf + 3, m.wall(), m.floor(), levels));
        all.addAll(wings);
        all.addAll(links);   // after the wings: a tunnel's last run carves its doorway into the room it reaches
        return Optional.of(new GenerationStub(new BlockPos(cx, surf, cz), b -> all.forEach(b::addPiece)));
    }

    /** one wing's jigsaw, started from the chunk holding x, z with its start piece at y; empty if none */
    private List<StructurePiece> wingAt(GenerationContext context, Wing w, int x, int z, int y) {
        return Doorways.sealed(context.structureTemplateManager(),
                jigsawAt(context, w.startPool(), w.size(), w.poolAliases(), x, z, y, maxDistance), null);
    }

    private static final int[][] CORNERS = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};

    /**
     * Layout "quarters": the wings at the corners of a square round the middle, in turn round it, each a level deeper.
     * Corners next to each other differ on one axis, so the tunnel from one wing to the next runs straight along it,
     * sloping down the whole way, with a short jog where the two first rooms don't line up.
     */
    private Optional<GenerationStub> placeQuarters(GenerationContext context, Mega m, int cx, int cz, int surf, int minY) {
        int turn = context.random().nextInt(4);
        List<StructurePiece> wings = new ArrayList<>();
        List<MegaPiece> links = new ArrayList<>();
        StructurePiece prev = null;
        int[] prevCorner = null;
        int placed = 0;
        for (int i = 0; i < m.wings().size() && i < 4; i++) {
            Wing w = m.wings().get(i);
            int[] c = CORNERS[(turn + i) % 4];
            List<StructurePiece> pieces = wingAt(context, w, cx + c[0] * m.spoke(), cz + c[1] * m.spoke(), Math.max(minY, surf - w.depth()));
            if (pieces.isEmpty()) break;   // the route goes through every wing in turn, so it stops at a gap
            StructurePiece first = pieces.get(0);
            if (prev == null) {
                // the way in: a stair from the surface, out of the first room on the side away from the next corner
                int[] next = CORNERS[(turn + 1) % 4];
                boolean alongX = next[0] != c[0];
                int dir = Integer.signum(alongX ? c[0] - next[0] : c[1] - next[1]);
                stair(context, links, first, alongX, dir, m);
            } else {
                boolean alongX = c[0] != prevCorner[0];
                int dir = Integer.signum(alongX ? c[0] - prevCorner[0] : c[1] - prevCorner[1]);
                link(links, prev, first, alongX, dir, m);
            }
            wings.addAll(pieces);
            prev = first;
            prevCorner = c;
            placed++;
        }
        if (placed < 2) return Optional.empty();
        List<StructurePiece> all = new ArrayList<>(wings);
        all.addAll(links);
        return Optional.of(new GenerationStub(new BlockPos(cx, surf, cz), b -> all.forEach(b::addPiece)));
    }

    private static int lo(BoundingBox b, boolean x) {
        return x ? b.minX() : b.minZ();
    }

    private static int hi(BoundingBox b, boolean x) {
        return x ? b.maxX() : b.maxZ();
    }

    /** the tunnel from room a down to room b, b lying dir along the axis from a */
    private static void link(List<MegaPiece> out, StructurePiece a, StructurePiece b, boolean alongX, int dir, Mega m) {
        BoundingBox ba = a.getBoundingBox(), bb = b.getBoundingBox();
        int ya = ba.minY() + 1, yb = bb.minY() + 1;
        int latA = (lo(ba, !alongX) + hi(ba, !alongX)) / 2, latB = (lo(bb, !alongX) + hi(bb, !alongX)) / 2;
        int nearA = dir > 0 ? hi(ba, alongX) : lo(ba, alongX), nearB = dir > 0 ? lo(bb, alongX) : hi(bb, alongX);
        int out1 = nearA + dir * 4, jog = nearB - dir * 4;
        run(out, alongX, nearA - dir * 3, out1, latA, ya, ya, m, a);   // the doorway out of room a
        run(out, alongX, out1, jog, latA, ya, yb, m, null);
        if (latB != latA) run(out, !alongX, latA, latB, jog, yb, yb, m, null);
        run(out, alongX, jog, nearB + dir * 3, latB, yb, yb, m, b);
    }

    /** the stair from the surface down into room a, leaving it dir along the axis: one block down for every two along */
    private static void stair(GenerationContext context, List<MegaPiece> out, StructurePiece a, boolean alongX, int dir, Mega m) {
        BoundingBox ba = a.getBoundingBox();
        int y = ba.minY() + 1;
        int lat = (lo(ba, !alongX) + hi(ba, !alongX)) / 2;
        int near = dir > 0 ? hi(ba, alongX) : lo(ba, alongX);
        int out1 = near + dir * 4;
        // the ground where the stair comes up: guess the length, look, and look again from there
        int top = y + 20;
        for (int k = 0; k < 2; k++) {
            int at = out1 + dir * 2 * Math.max(4, top - y);
            int x = alongX ? at : lat, z = alongX ? lat : at;
            top = Heights.at(context.chunkGenerator(), x, z, Heightmap.Types.WORLD_SURFACE_WG, context.heightAccessor(), context.randomState());
        }
        if (top <= y) return;
        run(out, alongX, near - dir * 3, out1, lat, y, y, m, a);
        run(out, alongX, out1, out1 + dir * 2 * (top - y), lat, y, top, m, null);
    }

    /**
     * A straight run from a to b along x (or z) at lat, its floor going from ya at a to yb at b, cut into lengths of 64
     * at most; the last one anchored.
     */
    private static void run(List<MegaPiece> out, boolean alongX, int a, int b, int lat, int ya, int yb, Mega m, StructurePiece anchor) {
        int step = b >= a ? 1 : -1;
        for (int s = a; ; s += step * 64) {
            int e = (b - s) * step <= 64 ? b : s + step * 64;
            MegaPiece p = ya == yb
                    ? (alongX ? MegaPiece.tunnel(s, lat, e, lat, ya, m.wall(), m.floor()) : MegaPiece.tunnel(lat, s, lat, e, ya, m.wall(), m.floor()))
                    : MegaPiece.slope(alongX, a, b, ya, yb, s, e, lat, m.wall(), m.floor());
            out.add(e == b && anchor != null ? p.anchoredTo(anchor) : p);
            if (e == b) break;
        }
    }

    @Override
    public BoundingBox adjustBoundingBox(BoundingBox box) {
        // the apron round the start piece is shaped too, so its chunks must see this structure
        return site.map(st -> box.inflatedBy(st.apron(), 0, st.apron())).orElseGet(() -> super.adjustBoundingBox(box));
    }

    @Override
    public void afterPlace(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator,
                           RandomSource random, BoundingBox chunkBox, ChunkPos chunkPos, PiecesContainer pieces) {
        if (pieces.isEmpty()) return;
        site.ifPresent(st -> shape(level, chunkBox, pieces, st));
        if (cover > 0) Bury.afterPlace(level, chunkBox, pieces.pieces());
        else if (!drain.isEmpty()) Bury.drain(level, chunkBox, pieces.pieces(), drain.equals("below"),
                q -> structureManager.getStructureWithPieceAt(q, net.minecraft.core.HolderSet.direct(level.registryAccess()
                        .lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).wrapAsHolder(this))).isValid());
        Entrances.afterPlace(level, chunkBox, pieces);
        // the building's own pieces only: a dungeon "below" sits under its base
        int base = pieces.pieces().get(0).getBoundingBox().minY();
        BoundingBox all = BoundingBox.encapsulatingBoxes(pieces.pieces().stream().map(StructurePiece::getBoundingBox)
                .filter(bb -> bb.maxY() >= base).toList()).orElse(pieces.calculateBoundingBox());
        int a = site.map(Site::apron).orElse(0) + 2;
        Plants.clear(level, new BoundingBox(all.minX() - a, all.minY() - 4, all.minZ() - a, all.maxX() + a, all.maxY() + 4, all.maxZ() + a), chunkBox);
    }

    private static void shape(WorldGenLevel level, BoundingBox chunkBox, PiecesContainer pieces, Site st) {
        BoundingBox b = pieces.pieces().get(0).getBoundingBox();
        int ground = b.minY() + st.ground();
        int a = st.apron();
        int minY = level.getMinY();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = Math.max(chunkBox.minX(), b.minX() - a); x <= Math.min(chunkBox.maxX(), b.maxX() + a); x++) {
            for (int z = Math.max(chunkBox.minZ(), b.minZ() - a); z <= Math.min(chunkBox.maxZ(), b.maxZ() + a); z++) {
                // distance from the piece, round at the corners, so the banks and cuts follow the land rather
                // than drawing a square round the build
                int ox = Math.max(0, Math.max(b.minX() - x, x - b.maxX())), oz = Math.max(0, Math.max(b.minZ() - z, z - b.maxZ()));
                int d = (int) Math.ceil(Math.sqrt(ox * ox + oz * oz));
                if (d > a) continue;
                if (d <= 0) {
                    // under the start piece: carry its lowest block in this column (up to the ground row) down to
                    // solid ground, so ditches, courts and footings all stand on something
                    BlockState base = Blocks.AIR.defaultBlockState();
                    int yb = b.minY();
                    for (; yb <= ground; yb++) {
                        base = level.getBlockState(p.set(x, yb, z));
                        if (base.isSolid() && base.getFluidState().isEmpty()) break;
                    }
                    if (yb > ground) continue;
                    if (base.is(BlockTags.DIRT) && !base.is(Blocks.DIRT)) base = Blocks.DIRT.defaultBlockState();
                    for (int y = yb - 1, n = 0; y > minY && n < 96 && open(level.getBlockState(p.set(x, y, z))); y--, n++) {
                        level.setBlock(p, base, 2);
                    }
                    continue;
                }
                int surf = Heights.placed(level, Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                // a tree's trunk or leaves are no ground: the apron reads the ground under them
                while (surf > minY && isTree(level.getBlockState(p.set(x, surf, z)))) surf--;
                BlockState top = level.getBlockState(p.set(x, surf, z));
                BlockState fill = top.is(BlockTags.DIRT) ? Blocks.DIRT.defaultBlockState()
                        : top.is(BlockTags.SAND) || top.is(BlockTags.TERRACOTTA) || top.is(BlockTags.BASE_STONE_OVERWORLD) ? top
                        : Blocks.DIRT.defaultBlockState();
                if (!top.isSolid()) top = Blocks.GRASS_BLOCK.defaultBlockState();
                if (surf < ground) {
                    // low side: stone steps out and down from the piece's edge, then an earth bank
                    int earth = Math.max(surf, ground - 5 - (d - 1));
                    int stone = d <= 3 && !st.footing().isEmpty() ? ground - 1 - 2 * d : Integer.MIN_VALUE;
                    for (int y = surf + 1; y <= Math.max(earth, stone); y++) {
                        BlockState s;
                        if (y > earth) {
                            s = st.footing().get(Math.floorMod(x * 31 + y * 17 + z * 7, st.footing().size()));
                        } else {
                            s = y == earth ? top : fill;
                        }
                        level.setBlock(p.set(x, y, z), s, 2);
                    }
                    if (earth > surf && stone <= earth) level.setBlock(p.set(x, earth, z), top, 2);
                } else if (surf > ground + d) {
                    // high side: cut the slope back, one block up per block out
                    int cut = ground + d;   // from the very top: grass on the old slope goes with it
                    for (int y = Math.max(surf, Heights.placed(level, Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1); y > cut; y--) {
                        if (!level.getBlockState(p.set(x, y, z)).isAir()) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                    }
                    level.setBlock(p.set(x, cut, z), top, 2);
                }
            }
        }
    }

    private static boolean open(BlockState s) {
        return s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty();
    }

    @Override
    public StructureType<?> type() {
        return OrbisNovusDungeons.VARIANTS.get();
    }

    private static boolean isTree(BlockState s) {
        return s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES);
    }
}
