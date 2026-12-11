package com.orbisnovus.dungeons;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.slf4j.Logger;

/**
 * A dungeon's mark on the surface: a small building over the top of its stair, or over a hatch where a ladder shaft
 * climbs from a deep hall. The start piece carries a DATA marker ("orbisnovus:entrance" where its stair comes out,
 * "orbisnovus:shaft" in the hall wall the ladder runs up), the entrance template one ("orbisnovus:anchor") just below
 * the matching cell of its ground course. The building stands on the ground at the median height of its footprint
 * (on footings over shallow water). A stair dungeon moves up to 12 blocks to meet it; where the ground is further off
 * the building stands on a plinth, or a ladder climbs from the stair to it. Only water deeper than the footings reach,
 * or ground far beyond that, leaves a dungeon without one.
 *
 * <pre>"entrance": {"pool": "orbisnovus_dungeons:crypt/entrance", "shaft": false, "ocean": false}</pre>
 */
public final class Entrances {
    public record Entrance(Holder<StructureTemplatePool> pool, boolean shaft, boolean ocean) {
        public static final Codec<Entrance> CODEC = RecordCodecBuilder.create(i -> i.group(
                StructureTemplatePool.CODEC.fieldOf("pool").forGetter(Entrance::pool),
                Codec.BOOL.optionalFieldOf("shaft", false).forGetter(Entrance::shaft),
                Codec.BOOL.optionalFieldOf("ocean", false).forGetter(Entrance::ocean)
        ).apply(i, Entrance::new));
    }

    private static final String STAIR = "orbisnovus:entrance", SHAFT = "orbisnovus:shaft", ANCHOR = "orbisnovus:anchor";
    private static final int MAX_SHIFT = 12, MAX_PROUD = 3, MAX_FOOTING = 16, MAX_LADDER = 48;
    private static final boolean TRACE = System.getenv("ORBISNOVUS_ENTRANCE_TRACE") != null;
    private static final Logger LOGGER = LogUtils.getLogger();

    private Entrances() {}

    /** The stub with the entrance added to its pieces (and the pieces moved to meet the ground, for a stair). */
    static Structure.GenerationStub wrap(Structure.GenerationContext context, Structure.GenerationStub stub, Entrance e, int cover) {
        return new Structure.GenerationStub(stub.position(), builder -> {
            List<StructurePiece> pieces = new ArrayList<>(stub.getPiecesBuilder().build().pieces());
            add(context, pieces, e, cover);
            pieces.forEach(builder::addPiece);
        });
    }

    private static void add(Structure.GenerationContext ctx, List<StructurePiece> pieces, Entrance e, int cover) {
        if (pieces.isEmpty() || !(pieces.get(0) instanceof PoolElementStructurePiece start)) return;
        String kind = e.pool().unwrapKey().map(Object::toString).orElse("?");
        StructureTemplateManager mgr = ctx.structureTemplateManager();
        Rotation rot = start.getRotation();
        BlockPos mark = marker(mgr, start.getElement(), start.getPosition(), rot, e.shaft() ? SHAFT : STAIR);
        if (mark == null) {
            trace(kind, null, "dropped: no marker");
            return;
        }
        StructurePoolElement el = e.pool().value().getRandomTemplate(RandomSource.create(ctx.seed() ^ mark.asLong()));
        BlockPos anchor = marker(mgr, el, BlockPos.ZERO, rot, ANCHOR);
        if (anchor == null) {
            trace(kind, mark, "dropped: no anchor");
            return;
        }
        BlockPos rel = anchor.above();                         // the anchor cell of its ground course
        BlockPos target = e.shaft() ? mark.relative(rot.rotate(Direction.SOUTH)) : mark;
        int g = ground(ctx, el.getBoundingBox(mgr, target.subtract(rel), rot), e.ocean());
        if (g == Integer.MIN_VALUE) {
            trace(kind, mark, "dropped: deep water");
            return;
        }
        String how;
        if (e.shaft()) {
            // ground below the hall's roof: the head stands on a plinth just above it
            int y = Math.max(g - 1, start.getBoundingBox().maxY() + 2);
            if (y - (g - 1) > MAX_FOOTING) {
                trace(kind, mark, "dropped: hall stands proud");
                return;
            }
            how = y > g - 1 ? "plinth " + (y - g + 1) : "ground";
            target = new BlockPos(target.getX(), y, target.getZ());
        } else {
            int top = mark.getY(), dy = g - 1 - top;
            // the stair comes out in the start piece's top layer: it must not stand proud of the ground round it
            BoundingBox sb = start.getBoundingBox();
            for (int[] c : new int[][]{{sb.minX(), sb.minZ()}, {sb.maxX(), sb.minZ()}, {sb.minX(), sb.maxZ()}, {sb.maxX(), sb.maxZ()}}) {
                dy = Math.min(dy, height(ctx, c[0], c[1], Heightmap.Types.OCEAN_FLOOR_WG) + MAX_PROUD - top);
            }
            dy = Math.max(-MAX_SHIFT, Math.min(MAX_SHIFT, dy));
            // a buried dungeon rises no further than its cover allows; the ladder climbs the rest
            if (cover > 0) dy = Math.min(dy, Math.max(0, Bury.headroom(ctx, pieces, cover)));
            int y = g - 1;
            if (y < top + dy) {                                // ground below the stair head: a plinth under the building
                if (top + dy - y > MAX_FOOTING) {
                    trace(kind, mark, "dropped: ground " + (top + dy - y) + " below the stair head");
                    return;
                }
                how = "plinth " + (top + dy - y);
                y = top + dy;
            } else if (y > top + dy) {                         // ground above it: a ladder climbs the rest
                if (y - top - dy > MAX_LADDER) {
                    trace(kind, mark, "dropped: ground " + (y - top - dy) + " above the stair head");
                    return;
                }
                how = "ladder " + (y - top - dy);
            } else {
                how = "ground";
            }
            for (StructurePiece p : pieces) p.move(0, dy, 0);
            how += " shift " + dy;
            target = new BlockPos(target.getX(), y, target.getZ());
        }
        trace(kind, mark, "placed: " + how);
        BlockPos pos = target.subtract(rel);
        pieces.add(new EntrancePiece(mgr, el, pos, 1, rot, el.getBoundingBox(mgr, pos, rot),
                LiquidSettings.IGNORE_WATERLOGGING));
    }

    private static void trace(String kind, BlockPos mark, String what) {
        if (TRACE) LOGGER.info("[entrance] {} at {}: {}", kind, mark == null ? "-" : mark.toShortString(), what);
    }

    /**
     * Median ground height (first free cell) of the footprint's corners and middle. Over shallow water a land kind
     * counts the water's top, so it stands on footings in the water; MIN_VALUE when the water is deeper than they reach.
     */
    private static int ground(Structure.GenerationContext ctx, BoundingBox b, boolean ocean) {
        int mx = (b.minX() + b.maxX()) / 2, mz = (b.minZ() + b.maxZ()) / 2;
        int[][] at = {{b.minX(), b.minZ()}, {b.maxX(), b.minZ()}, {b.minX(), b.maxZ()}, {b.maxX(), b.maxZ()}, {mx, mz}};
        int[] hs = new int[at.length];
        for (int i = 0; i < at.length; i++) {
            int floor = height(ctx, at[i][0], at[i][1], Heightmap.Types.OCEAN_FLOOR_WG);
            int surface = ocean ? floor : height(ctx, at[i][0], at[i][1], Heightmap.Types.WORLD_SURFACE_WG);
            if (surface - floor > MAX_FOOTING) return Integer.MIN_VALUE;
            hs[i] = surface;
        }
        Arrays.sort(hs);
        return hs[hs.length / 2];
    }

    private static int height(Structure.GenerationContext ctx, int x, int z, Heightmap.Types type) {
        return Heights.at(ctx.chunkGenerator(), x, z, type, ctx.heightAccessor(), ctx.randomState());
    }

    private static BlockPos marker(StructureTemplateManager mgr, StructurePoolElement el, BlockPos pos, Rotation rot, String name) {
        if (!(el instanceof SinglePoolElement single)) return null;
        for (StructureTemplate.StructureBlockInfo info : single.getDataMarkers(mgr, pos, rot, true)) {
            if (info.nbt() != null && name.equals(info.nbt().getStringOr("metadata", ""))) return info.pos();
        }
        return null;
    }

    /** Footings under the entrance's ground course, then (for a shaft) the ladder and its lining up to the hatch. */
    static void afterPlace(WorldGenLevel level, BoundingBox chunkBox, PiecesContainer pieces) {
        List<StructurePiece> list = pieces.pieces();
        PoolElementStructurePiece ent = null;
        for (StructurePiece p : list) {
            if (p instanceof PoolElementStructurePiece pe && pe.getElement().toString().contains("/entrance")) ent = pe;
        }
        if (ent == null || !(list.get(0) instanceof PoolElementStructurePiece start)) return;
        if (level.getServer() == null) return;
        StructureTemplateManager mgr = level.getServer().getStructureTemplateManager();
        Rotation rot = ent.getRotation();
        BlockPos anchor = marker(mgr, ent.getElement(), ent.getPosition(), rot, ANCHOR);
        if (anchor == null) return;
        BlockPos hatch = anchor.above();
        BlockPos mark = marker(mgr, start.getElement(), start.getPosition(), start.getRotation(), SHAFT);
        Direction south = rot.rotate(Direction.SOUTH);
        // a stair dungeon lower than the ground: a ladder climbs the stair hole from its top tread to the building
        BlockPos stair = mark == null ? marker(mgr, start.getElement(), start.getPosition(), start.getRotation(), STAIR) : null;
        boolean ladder = stair != null && stair.getY() < hatch.getY();
        footings(level, chunkBox, ent.getBoundingBox(), hatch, south, mark != null, ladder);
        if (mark != null) {
            shaft(level, chunkBox, list, ent, mark, hatch, south);
        } else if (ladder) {
            shaft(level, chunkBox, list, ent, new BlockPos(hatch.getX(), stair.getY() + 1, hatch.getZ()), hatch.relative(south).above(), south);
        }
    }

    private static void footings(WorldGenLevel level, BoundingBox chunkBox, BoundingBox b, BlockPos hatch, Direction south, boolean shaft,
                                 boolean ladder) {
        int y0 = hatch.getY();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockState spare = null;
        for (int x = Math.max(chunkBox.minX(), b.minX()); x <= Math.min(chunkBox.maxX(), b.maxX()) && spare == null; x++) {
            for (int z = Math.max(chunkBox.minZ(), b.minZ()); z <= Math.min(chunkBox.maxZ(), b.maxZ()) && spare == null; z++) {
                BlockState s = level.getBlockState(p.set(x, y0, z));
                if (s.isCollisionShapeFullBlock(level, p) && !s.is(BlockTags.DIRT) && !(s.getBlock() instanceof FallingBlock)) spare = s;
            }
        }
        if (spare == null) spare = Blocks.STONE_BRICKS.defaultBlockState();
        for (int x = Math.max(chunkBox.minX(), b.minX()); x <= Math.min(chunkBox.maxX(), b.maxX()); x++) {
            for (int z = Math.max(chunkBox.minZ(), b.minZ()); z <= Math.min(chunkBox.maxZ(), b.maxZ()); z++) {
                int dx = x - hatch.getX(), dz = z - hatch.getZ();
                int fwd = dx * south.getStepX() + dz * south.getStepZ();
                int side = Math.abs(dx * south.getStepZ() - dz * south.getStepX());
                boolean way = shaft ? dx == 0 && dz == 0 : ladder ? side == 0 && fwd == 1 : side <= 1 && fwd >= 1;   // the way down stays open
                BlockState s = level.getBlockState(p.set(x, y0, z));
                if (!s.getFluidState().isEmpty()) {   // a ground course in water: dried, solid but for the way down, so none pours in
                    s = dry(s, way ? Blocks.AIR.defaultBlockState() : spare);
                    level.setBlock(p, s, 2);
                }
                if (way) continue;
                if (ladder && side <= 1 && fwd >= 1 && fwd <= 4 && open(s)) {   // the stair hole with no stair under it: floored
                    level.setBlock(p, spare, 2);
                    s = spare;
                }
                if (!s.isSolid() || !s.getFluidState().isEmpty()) continue;
                BlockState fill = !s.isCollisionShapeFullBlock(level, p) ? spare
                        : s.is(BlockTags.DIRT) ? Blocks.DIRT.defaultBlockState()
                        : s.is(Blocks.SAND) ? Blocks.SANDSTONE.defaultBlockState()
                        : s.is(Blocks.RED_SAND) ? Blocks.RED_SANDSTONE.defaultBlockState()
                        : s.getBlock() instanceof FallingBlock ? Blocks.STONE.defaultBlockState() : s;
                for (int y = y0 - 1, n = 0; n < MAX_FOOTING && open(level.getBlockState(p.set(x, y, z))); y--, n++) {
                    level.setBlock(p, fill, 2);
                }
            }
        }
    }

    private static BlockState dry(BlockState s, BlockState fill) {
        return s.hasProperty(BlockStateProperties.WATERLOGGED) ? s.setValue(BlockStateProperties.WATERLOGGED, false) : fill;
    }

    /** A ladder up the column south of the marker, from the hall to under the hatch, walled where it leaves the pieces. */
    private static void shaft(WorldGenLevel level, BoundingBox chunkBox, List<StructurePiece> list, StructurePiece ent,
                              BlockPos mark, BlockPos hatch, Direction south) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockState lining = Blocks.COBBLESTONE.defaultBlockState();
        for (Direction d : new Direction[]{south.getClockWise(), south.getCounterClockWise()}) {
            if (!chunkBox.isInside(p.set(mark.relative(d)))) continue;   // a neighbour chunk may not be loaded yet
            BlockState s = level.getBlockState(p);
            if (s.isCollisionShapeFullBlock(level, p)) {
                lining = s;
                break;
            }
        }
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, south);
        int cx = hatch.getX(), cz = hatch.getZ();
        for (int y = mark.getY(); y < hatch.getY(); y++) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    p.set(cx + ox, y, cz + oz);
                    if (!chunkBox.isInside(p)) continue;
                    if (ox == 0 && oz == 0) {
                        level.setBlock(p, ladder, 2);
                        continue;
                    }
                    BlockState s = level.getBlockState(p);
                    boolean back = cx + ox == mark.getX() && cz + oz == mark.getZ();    // the wall the ladder hangs on
                    if (back ? !s.isCollisionShapeFullBlock(level, p) : open(s) && outside(list, ent, p)) {
                        level.setBlock(p, lining, 2);
                    } else if (!s.getFluidState().isEmpty()) {   // water inside the start or another piece: sealed too
                        level.setBlock(p, dry(s, lining), 2);
                    }
                }
            }
        }
    }

    private static boolean outside(List<StructurePiece> list, StructurePiece ent, BlockPos p) {
        for (StructurePiece piece : list) {
            if (piece != ent && piece.getBoundingBox().isInside(p)) return false;
        }
        return true;
    }

    private static boolean open(BlockState s) {
        return s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty();
    }
}
