package com.orbisnovus.dungeons;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * Keeps a procedural dungeon under the ground and dry ({@code "cover": 6} on the structure).
 * <ul>
 * <li>{@link #headroom}: how far the pieces may rise and still keep {@code cover} blocks of ground over every piece but
 *     the start (whose stair comes up to the entrance). The structure sinks by any shortfall; the entrance stair rises no
 *     further than the headroom, and a ladder climbs the rest.</li>
 * <li>{@link #afterPlace}: water and lava inside the pieces are drained (waterlogged blocks dried) and a 1-block shell
 *     round them is sealed in the dungeon's own wall block wherever it holds fluid, touches fluid, or (beside any piece
 *     but the start) lies open to the sky. Dark caves that cut in stay open. Flooded rooms, cisterns, gardens, forges and lava traps keep their own fluid.</li>
 * <li>{@link #drain}: the same draining and sealing for structures that stand where they are ({@code "drain"} on the
 *     structure): no sinking and no sealing against the sky, only the jigsaw pieces (the shafts, wells and entrances
 *     seal themselves), and only below the ground or sea floor, so lakes, rivers and the sea beside them stay; a
 *     piece wholly under the ground at its middle is drained top to bottom, though a cave or ravine dips below it.
 *     {@code "below"} does this for the dungeon under a castle alone.</li>
 * </ul>
 * Water and lava that a piece's own template places, and blocks it places waterlogged, stay in every mode.
 */
final class Bury {
    private Bury() {}

    /** least (ground - cover - top) over the pieces but the first; Integer.MAX_VALUE with only the start */
    static int headroom(Structure.GenerationContext ctx, List<StructurePiece> pieces, int cover) {
        int h = Integer.MAX_VALUE;
        for (int i = 1; i < pieces.size(); i++) {
            StructurePiece p = pieces.get(i);
            if (p instanceof EntrancePiece) continue;
            BoundingBox b = p.getBoundingBox();
            for (int x = b.minX(); ; x = Math.min(b.maxX(), x + 4)) {
                for (int z = b.minZ(); ; z = Math.min(b.maxZ(), z + 4)) {
                    int g = Heights.at(ctx.chunkGenerator(), x, z, Heightmap.Types.OCEAN_FLOOR_WG, ctx.heightAccessor(), ctx.randomState());
                    h = Math.min(h, g - cover - b.maxY() - 1);
                    if (z == b.maxZ()) break;
                }
                if (x == b.maxX()) break;
            }
        }
        return h;
    }

    /** sinks the pieces by any shortfall of cover, no lower than 8 above the world's floor */
    static void sink(Structure.GenerationContext ctx, List<StructurePiece> pieces, int cover) {
        int h = headroom(ctx, pieces, cover);
        if (h >= 0 || h == Integer.MAX_VALUE) return;
        int low = pieces.stream().mapToInt(p -> p.getBoundingBox().minY()).min().orElse(0);
        int dy = Math.max(h, ctx.heightAccessor().getMinBuildHeight() + 8 - low);
        if (dy < 0) pieces.forEach(p -> p.move(0, dy, 0));
    }

    static void afterPlace(WorldGenLevel level, BoundingBox chunkBox, List<StructurePiece> pieces) {
        run(level, chunkBox, pieces, true, false, q -> false);
    }

    /** drains and seals the jigsaw pieces below the ground where they stand; {@code below}: only those under the start */
    static void drain(WorldGenLevel level, BoundingBox chunkBox, List<StructurePiece> pieces, boolean below,
                      java.util.function.Predicate<BlockPos> other) {
        run(level, chunkBox, pieces, false, below, other);
    }

    private static void run(WorldGenLevel level, BoundingBox chunkBox, List<StructurePiece> pieces, boolean cover, boolean below,
                            java.util.function.Predicate<BlockPos> other) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockState[] last = {null};
        StructureTemplateManager mgr = level.getServer() != null ? level.getServer().getStructureManager() : null;
        int base = pieces.get(0).getBoundingBox().minY();
        for (int i = 0; i < pieces.size(); i++) {
            StructurePiece piece = pieces.get(i);
            if (piece instanceof EntrancePiece) continue;
            if (!cover && !(piece instanceof PoolElementStructurePiece)) continue;
            BoundingBox b = piece.getBoundingBox();
            if (below && (i == 0 || b.maxY() >= base)) continue;
            if (b.maxX() + 1 < chunkBox.minX() || b.minX() - 1 > chunkBox.maxX() || b.maxZ() + 1 < chunkBox.minZ() || b.minZ() - 1 > chunkBox.maxZ()) continue;
            boolean keepWater = cover && piece instanceof PoolElementStructurePiece pe && keeps(pe.getElement());
            boolean sky = cover && i > 0;
            int x0 = Math.max(chunkBox.minX(), b.minX() - 1), x1 = Math.min(chunkBox.maxX(), b.maxX() + 1);
            int z0 = Math.max(chunkBox.minZ(), b.minZ() - 1), z1 = Math.min(chunkBox.maxZ(), b.maxZ() + 1);
            // a piece under the ground at its middle (clamped into this chunk) drains whole, though a cave dips below it
            boolean buried = !cover && level.getHeight(Heightmap.Types.OCEAN_FLOOR,
                    Math.max(x0, Math.min(x1, (b.minX() + b.maxX()) / 2)), Math.max(z0, Math.min(z1, (b.minZ() + b.maxZ()) / 2))) > b.maxY();
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    int top = sky ? level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) : Integer.MAX_VALUE;
                    int ground = cover || buried ? Integer.MAX_VALUE : level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                    for (int y = b.minY() - 1; y <= Math.min(b.maxY() + 1, ground - 1); y++) {
                        p.set(x, y, z);
                        BlockState s = level.getBlockState(p);
                        if (b.isInside(p)) {
                            if (keepWater || s.getFluidState().isEmpty()) continue;
                            if (!designed(mgr, piece, p, s)) drain(level, p, s);
                            continue;
                        }
                        if (inside(pieces, p) || other.test(p)) continue;   // a huge site's pieces sit in other starts
                        boolean wet = !s.getFluidState().isEmpty();
                        boolean open = s.isAir() || s.canBeReplaced();
                        if (!wet && !(open && (y >= top && y <= b.maxY() || touchesFluid(level, chunkBox, p)))) continue;
                        BlockState wall = wall(level, chunkBox, pieces, p, last);
                        level.setBlock(p, wall, 2);
                    }
                }
            }
        }
    }

    /** rooms whose own water or lava is part of the build: flooded rooms, cisterns, gardens, forges, lava traps */
    private static boolean keeps(StructurePoolElement element) {
        return info(element).keeps();
    }

    private static final String[] KEEP = {"room_flooded", "room_cistern", "room_garden", "room_forge", "trap_lava"};

    private static final Pattern TEMPLATE = Pattern.compile("Left\\[([^\\]]+)\\]");

    /** an element's template id (null for none) and whether its room keeps its fluid, read once per element */
    private record ElementInfo(ResourceLocation id, boolean keeps) {
    }

    private static final Map<StructurePoolElement, ElementInfo> ELEMENTS = Collections.synchronizedMap(new WeakHashMap<>());
    /** per template: the sorted packed positions (relative to the piece, per rotation and block, null for water and
     *  lava) where the template places that fluid or that block waterlogged */
    private static final Map<StructureTemplate, Map<Object, long[]>> SHAPES = Collections.synchronizedMap(new WeakHashMap<>());

    private static ElementInfo info(StructurePoolElement element) {
        ElementInfo e = ELEMENTS.get(element);
        if (e != null) return e;
        String text = element.toString();
        Matcher m = TEMPLATE.matcher(text);
        boolean keep = false;
        for (String k : KEEP) keep |= text.contains(k);
        e = new ElementInfo(m.find() ? ResourceLocation.tryParse(m.group(1)) : null, keep);
        ELEMENTS.put(element, e);
        return e;
    }

    /** whether the piece's own template places this fluid (puddles, wells, lava lakes) or this block waterlogged */
    private static boolean designed(StructureTemplateManager mgr, StructurePiece piece, BlockPos p, BlockState s) {
        if (mgr == null || !(piece instanceof PoolElementStructurePiece pe)) return false;
        ResourceLocation id = info(pe.getElement()).id();
        if (id == null) return false;
        Optional<StructureTemplate> t = mgr.get(id);
        if (t.isEmpty()) return false;
        boolean fluid = s.getBlock() instanceof LiquidBlock;
        Rotation rot = pe.getRotation();
        Object key = fluid ? rot : List.of(rot, s.getBlock());
        Map<Object, long[]> shapes;
        synchronized (SHAPES) {
            shapes = SHAPES.computeIfAbsent(t.get(), k -> new java.util.concurrent.ConcurrentHashMap<>());
        }
        long[] cells = shapes.computeIfAbsent(key, k -> cells(t.get(), rot, fluid ? null : s.getBlock()));
        return Arrays.binarySearch(cells, p.subtract(pe.getPosition()).asLong()) >= 0;
    }

    private static long[] cells(StructureTemplate t, Rotation rot, Block block) {
        StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rot);
        java.util.ArrayList<Long> out = new java.util.ArrayList<>();
        for (Block b : block == null ? new Block[]{Blocks.WATER, Blocks.LAVA} : new Block[]{block}) {
            for (StructureTemplate.StructureBlockInfo info : t.filterBlocks(BlockPos.ZERO, settings, b, true)) {
                if (block == null || info.state().hasProperty(BlockStateProperties.WATERLOGGED)
                        && info.state().getValue(BlockStateProperties.WATERLOGGED)) {
                    out.add(info.pos().asLong());
                }
            }
        }
        long[] a = out.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(a);
        return a;
    }

    private static void drain(WorldGenLevel level, BlockPos p, BlockState s) {
        if (s.getFluidState().isEmpty()) return;
        if (s.getBlock() instanceof LiquidBlock || s.is(Blocks.BUBBLE_COLUMN)) {
            level.setBlock(p, Blocks.CAVE_AIR.defaultBlockState(), 2);
        } else if (s.hasProperty(BlockStateProperties.WATERLOGGED)) {
            level.setBlock(p, s.setValue(BlockStateProperties.WATERLOGGED, false), 2);
        } else if (s.canBeReplaced()) {   // seagrass, kelp and the like
            level.setBlock(p, Blocks.CAVE_AIR.defaultBlockState(), 2);
        }
    }

    private static boolean inside(List<StructurePiece> pieces, BlockPos p) {
        for (StructurePiece q : pieces) {
            if (q.getBoundingBox().isInside(p)) return true;
        }
        return false;
    }

    private static boolean touchesFluid(WorldGenLevel level, BoundingBox chunkBox, BlockPos p) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (Direction d : Direction.values()) {
            q.setWithOffset(p, d);
            // across a chunk border too, where the neighbour is readable, so a border lake or aquifer is sealed out
            if ((chunkBox.isInside(q) || level.hasChunk(SectionPos.blockToSectionCoord(q.getX()), SectionPos.blockToSectionCoord(q.getZ())))
                    && !level.getBlockState(q).getFluidState().isEmpty()) return true;
        }
        return false;
    }

    /** the wall block of the piece beside the cell: a full block without a block entity, else the last one used */
    private static BlockState wall(WorldGenLevel level, BoundingBox chunkBox, List<StructurePiece> pieces, BlockPos p, BlockState[] last) {
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (Direction d : Direction.values()) {
            q.setWithOffset(p, d);
            if (!chunkBox.isInside(q) || !inside(pieces, q)) continue;
            BlockState s = level.getBlockState(q);
            if (!s.hasBlockEntity() && s.getFluidState().isEmpty() && s.isCollisionShapeFullBlock(level, q)
                    && !(s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) {
                last[0] = s;
                return s;
            }
        }
        return last[0] != null ? last[0] : Blocks.STONE_BRICKS.defaultBlockState();
    }
}
