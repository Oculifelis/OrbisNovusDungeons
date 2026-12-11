package com.orbisnovus.dungeons;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * The links of a megadungeon (VariantStructure "mega"): the central shaft from the surface down past every level, and
 * the level tunnels from the shaft out to each wing. Both are carved straight through the ground: inside goes to air,
 * the floor is always laid, and the shell fills only solid ground or fluid round the inside, so where two links cross
 * or a link meets a cave the open space stays open whichever chunk is placed first.
 *
 * A shaft is a round well of radius {@code r} from {@code bottom} to {@code top}, a ladder up its north side, a ring
 * landing at each level's floor ({@code levels}) and a low broken ring wall above the ground. A tunnel is a straight run
 * along x or z, 3 wide and 4 high inside, at most 64 long so no chunk's start reaches far. A slope is a stretch of a
 * longer run whose floor goes evenly from one height to another, with a stair block at each step; it keeps the whole
 * run's ends (in {@code levels}: from, to, floor at from, floor at to) so the stretches meet without a seam.
 */
public class MegaPiece extends StructurePiece implements LargeSites.Anchored {
    private static final int SHAFT = 0, TUNNEL_X = 1, TUNNEL_Z = 2, SLOPE_X = 3, SLOPE_Z = 4, WELL = 5, SEAL = 6;
    private final int mode;
    private final BlockState wall, floor;
    private final int[] levels;
    /** the piece this one must be placed after (a tunnel's last run carves into its wing's first room); not saved */
    private transient StructurePiece anchor;

    private MegaPiece(int mode, BoundingBox box, BlockState wall, BlockState floor, int[] levels) {
        super(OrbisNovusDungeons.MEGA_PIECE.get(), 0, box);
        this.mode = mode;
        this.wall = wall;
        this.floor = floor;
        this.levels = levels;
    }

    /** a well round x, z of radius r (inside), from bottom (its floor) up to top (the ring wall's top) */
    static MegaPiece shaft(int x, int z, int r, int bottom, int top, BlockState wall, BlockState floor, int[] levels) {
        int o = r + 3;   // landings reach 2 out past the shell
        return new MegaPiece(SHAFT, new BoundingBox(x - o, bottom, z - o, x + o, top, z + o), wall, floor, levels);
    }

    /**
     * A well down from a building into the dungeon under it (VariantStructure "below"): one ladder column at x, z from
     * the first room's floor (bottom) up through the building's well water (top and top - 1, the ladder waterlogged
     * there). The ground round the column is walled below shellTop (the building's own base stays as it is), and where
     * the column crosses open space, such as the room it ends in, a pillar on its north side holds the ladder.
     */
    static MegaPiece well(int x, int z, int bottom, int top, int shellTop, BlockState wall, BlockState floor) {
        return new MegaPiece(WELL, new BoundingBox(x - 1, bottom, z - 1, x + 1, top, z + 1), wall, floor, new int[]{shellTop});
    }

    /**
     * A doorway no piece joined (see Doorways): the opening 3 wide and 4 high in the plane of the jigsaw at j, which
     * faces out. Where it opens onto solid ground it is walled up with the wall beside it; onto a cave or the open air
     * it stays open.
     */
    static MegaPiece seal(BlockPos j, Direction out) {
        BoundingBox box = out.getAxis() == Direction.Axis.Z
                ? new BoundingBox(j.getX() - 1, j.getY(), j.getZ(), j.getX() + 1, j.getY() + 3, j.getZ())
                : new BoundingBox(j.getX(), j.getY(), j.getZ() - 1, j.getX(), j.getY() + 3, j.getZ() + 1);
        BlockState bricks = Blocks.STONE_BRICKS.defaultBlockState();
        return new MegaPiece(SEAL, box, bricks, bricks, new int[]{out.get3DDataValue()});
    }

    /** a run from (x1, z1) to (x2, z2), one of them equal, with its floor at y */
    static MegaPiece tunnel(int x1, int z1, int x2, int z2, int y, BlockState wall, BlockState floor) {
        boolean alongX = z1 == z2;
        int ax = Math.min(x1, x2), bx = Math.max(x1, x2), az = Math.min(z1, z2), bz = Math.max(z1, z2);
        BoundingBox box = alongX ? new BoundingBox(ax, y, az - 2, bx, y + 5, bz + 2)
                : new BoundingBox(ax - 2, y, az, bx + 2, y + 5, bz);
        return new MegaPiece(alongX ? TUNNEL_X : TUNNEL_Z, box, wall, floor, new int[0]);
    }

    /** the stretch s..e of a run from ga (floor ya) to gb (floor yb) along x (or z) at lat */
    static MegaPiece slope(boolean alongX, int ga, int gb, int ya, int yb, int s, int e, int lat, BlockState wall, BlockState floor) {
        int[] run = {ga, gb, ya, yb};
        int a = Math.min(s, e), b = Math.max(s, e);
        int y0 = Math.min(floorAt(run, a), floorAt(run, b)), y1 = Math.max(floorAt(run, a), floorAt(run, b)) + 5;
        BoundingBox box = alongX ? new BoundingBox(a, y0, lat - 2, b, y1, lat + 2) : new BoundingBox(lat - 2, y0, a, lat + 2, y1, b);
        return new MegaPiece(alongX ? SLOPE_X : SLOPE_Z, box, wall, floor, run);
    }

    private static int floorAt(int[] run, int c) {
        if (run[1] == run[0]) return run[2];
        return run[2] + (int) Math.round((run[3] - run[2]) * (double) (c - run[0]) / (run[1] - run[0]));
    }

    MegaPiece anchoredTo(StructurePiece p) {
        this.anchor = p;
        return this;
    }

    @Override
    public StructurePiece anchor() {
        return anchor;
    }

    public MegaPiece(StructurePieceSerializationContext context, CompoundTag tag) {
        super(OrbisNovusDungeons.MEGA_PIECE.get(), tag);
        this.mode = (tag.contains("Mode") ? tag.getInt("Mode") : TUNNEL_X);
        this.wall = block((tag.contains("Wall") ? tag.getString("Wall") : "minecraft:stone_bricks"));
        this.floor = block((tag.contains("Floor") ? tag.getString("Floor") : "minecraft:stone_bricks"));
        this.levels = tag.getIntArray("Levels");
    }

    private static BlockState block(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? Blocks.STONE_BRICKS.defaultBlockState()
                : BuiltInRegistries.BLOCK.getOptional(rl).orElse(Blocks.STONE_BRICKS).defaultBlockState();
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        tag.putInt("Mode", mode);
        tag.putString("Wall", BuiltInRegistries.BLOCK.getKey(wall.getBlock()).toString());
        tag.putString("Floor", BuiltInRegistries.BLOCK.getKey(floor.getBlock()).toString());
        tag.putIntArray("Levels", levels);
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator,
                            RandomSource random, BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        if (mode == SHAFT) shaft(level, chunkBB);
        else if (mode == WELL) well(level, chunkBB);
        else if (mode == SEAL) seal(level, chunkBB);
        else if (mode == SLOPE_X || mode == SLOPE_Z) slope(level, chunkBB);
        else tunnel(level, chunkBB);
    }

    private void tunnel(WorldGenLevel level, BoundingBox chunkBB) {
        BoundingBox b = boundingBox;
        boolean alongX = mode == TUNNEL_X;
        int y = b.minY();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = Math.max(b.minX(), chunkBB.minX()); x <= Math.min(b.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(b.minZ(), chunkBB.minZ()); z <= Math.min(b.maxZ(), chunkBB.maxZ()); z++) {
                // across the run: -2 and 2 are the side shell, -1..1 the inside
                int across = alongX ? z - (b.minZ() + 2) : x - (b.minX() + 2);
                boolean side = Math.abs(across) == 2;
                for (int yy = y; yy <= y + 5; yy++) {
                    p.set(x, yy, z);
                    if (yy == y) {
                        set(level, p, floor);
                    } else if (side || yy == y + 5) {
                        shell(level, p);
                    } else {
                        set(level, p, Blocks.CAVE_AIR.defaultBlockState());
                    }
                }
                if (across == 0 && Math.floorMod(alongX ? x : z, 9) == 0) {
                    // a lantern hung from the roof now and then, down the middle
                    set(level, p.set(x, y + 4, z), lantern().defaultBlockState()
                            .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true));
                }
            }
        }
    }

    private void slope(WorldGenLevel level, BoundingBox chunkBB) {
        BoundingBox b = boundingBox;
        boolean alongX = mode == SLOPE_X;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = Math.max(b.minX(), chunkBB.minX()); x <= Math.min(b.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(b.minZ(), chunkBB.minZ()); z <= Math.min(b.maxZ(), chunkBB.maxZ()); z++) {
                int c = alongX ? x : z;
                int y = floorAt(levels, c);
                int across = alongX ? z - (b.minZ() + 2) : x - (b.minX() + 2);
                boolean side = Math.abs(across) == 2;
                for (int yy = y; yy <= y + 5; yy++) {
                    p.set(x, yy, z);
                    if (yy == y) set(level, p, floor);
                    else if (side || yy == y + 5) shell(level, p);
                    else set(level, p, Blocks.CAVE_AIR.defaultBlockState());
                }
                if (side) continue;
                // a step up from the column before (or after): a stair facing the way up
                Direction up = null;
                if (y > floorAt(levels, c - 1)) up = alongX ? Direction.EAST : Direction.SOUTH;
                else if (y > floorAt(levels, c + 1)) up = alongX ? Direction.WEST : Direction.NORTH;
                if (up != null) set(level, p.set(x, y, z), stairs()
                        .setValue(net.minecraft.world.level.block.StairBlock.FACING, up));
                if (across == 0 && Math.floorMod(c, 9) == 0) {
                    set(level, p.set(x, y + 4, z), lantern().defaultBlockState()
                            .setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true));
                }
            }
        }
    }

    private void shaft(WorldGenLevel level, BoundingBox chunkBB) {
        BoundingBox b = boundingBox;
        int cx = (b.minX() + b.maxX()) / 2, cz = (b.minZ() + b.maxZ()) / 2;
        int r = (b.getXSpan() - 1) / 2 - 3;
        int bottom = b.minY(), top = b.maxY();
        int ground = top - 3;   // the ring wall stands 3 above the ground it was laid out on
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.SOUTH);
        for (int x = Math.max(b.minX(), chunkBB.minX()); x <= Math.min(b.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(b.minZ(), chunkBB.minZ()); z <= Math.min(b.maxZ(), chunkBB.maxZ()); z++) {
                double d = Math.sqrt((x - cx) * (x - cx) + (z - cz) * (z - cz));
                if (d > r + 1.5) {
                    // round the shell: only the landings reach out here, as short stubs into each tunnel
                    continue;
                }
                boolean inside = d <= r + 0.5;
                for (int y = bottom; y <= top; y++) {
                    p.set(x, y, z);
                    if (y == bottom) {
                        set(level, p, floor);
                    } else if (!inside) {
                        if (y <= ground) shell(level, p);
                        else if (Math.floorMod(x * 7 + z * 13, 5) < 3 && y <= ground + 1 + Math.floorMod(x + z, 3)) set(level, p, wall);
                    } else if (isLanding(y) && d >= r - 1.5) {
                        set(level, p, floor);   // a ring 2 wide round the well at each level's floor
                    } else if (y < ground + 1) {
                        set(level, p, Blocks.CAVE_AIR.defaultBlockState());
                    }
                }
                // the ladder up the north side, on the shell's inner face
                if (x == cx && z == cz - r) {
                    for (int y = bottom + 1; y <= ground; y++) set(level, p.set(x, y, z), ladder);
                }
            }
        }
    }

    private void well(WorldGenLevel level, BoundingBox chunkBB) {
        BoundingBox b = boundingBox;
        int cx = b.minX() + 1, cz = b.minZ() + 1;
        int shellTop = levels.length > 0 ? levels[0] : b.maxY();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = Math.max(b.minX(), chunkBB.minX()); x <= Math.min(b.maxX(), chunkBB.maxX()); x++) {
            for (int z = Math.max(b.minZ(), chunkBB.minZ()); z <= Math.min(b.maxZ(), chunkBB.maxZ()); z++) {
                if (x == cx && z == cz) continue;
                for (int y = b.minY() + 1; y < shellTop; y++) shell(level, p.set(x, y, z));
            }
        }
        if (!chunkBB.isInside(new BlockPos(cx, b.minY(), cz))) return;
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.SOUTH);
        for (int y = b.minY() + 1; y <= b.maxY(); y++) {
            if (y < shellTop && chunkBB.isInside(p.set(cx, y, cz - 1))   // the pillar's chunk builds it
                    && !level.getBlockState(p).isFaceSturdy(level, p, Direction.SOUTH)) set(level, p, wall);   // a pillar to hold it
            boolean wet = y >= b.maxY() - 1;
            set(level, p.set(cx, y, cz), ladder.setValue(LadderBlock.WATERLOGGED, wet));
        }
    }

    private void seal(WorldGenLevel level, BoundingBox chunkBB) {
        if (levels.length == 0) return;
        BoundingBox b = boundingBox;
        Direction out = Direction.from3DDataValue(levels[0]);
        boolean acrossX = out.getAxis() == Direction.Axis.Z;   // the opening spans x when it faces along z
        int cx = acrossX ? b.minX() + 1 : b.minX(), cz = acrossX ? b.minZ() : b.minZ() + 1, y = b.minY();
        int ax = acrossX ? 1 : 0, az = acrossX ? 0 : 1;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        // onto solid ground: most of the 3 x 3 just outside the opening
        int solid = 0;
        for (int l = -1; l <= 1; l++) {
            for (int dy = 0; dy <= 2; dy++) {
                p.set(cx + ax * l + out.getStepX(), y + dy, cz + az * l + out.getStepZ());
                if (!chunkBB.isInside(p) && !level.hasChunk(p.getX() >> 4, p.getZ() >> 4)) {
                    solid++;   // a chunk this one can't read: taken as ground, so the opening is walled up
                    continue;
                }
                BlockState s = level.getBlockState(p);
                if (s.blocksMotion() && s.getFluidState().isEmpty()) solid++;
            }
        }
        if (solid < 5) return;
        // the wall beside the opening, then above it, then the floor under it, in this chunk only so every chunk of
        // the opening reads the same blocks; built blocks before natural ground
        BlockState built = null, natural = null;
        int[][] frame = new int[28][];
        int n = 0;
        for (int dy = 0; dy <= 3; dy++) {
            frame[n++] = new int[]{-2, dy};
            frame[n++] = new int[]{2, dy};
        }
        for (int l = -2; l <= 2; l++) frame[n++] = new int[]{l, 4};
        for (int l = -1; l <= 1; l++) frame[n++] = new int[]{l, -1};
        for (int dy = 3; dy >= 0; dy--) for (int l = -1; l <= 1; l++) frame[n++] = new int[]{l, dy};   // a narrower opening's own frame
        for (int i = 0; i < n && built == null; i++) {
            p.set(cx + ax * frame[i][0], y + frame[i][1], cz + az * frame[i][0]);
            if (!chunkBB.isInside(p)) continue;
            BlockState s = level.getBlockState(p);
            if (!s.isCollisionShapeFullBlock(level, p) || s.hasBlockEntity()) continue;
            if (natural(s)) {
                if (natural == null) natural = s;
            } else {
                built = s;
            }
        }
        BlockState fill = built != null ? built : natural != null ? natural : wall;
        for (int l = -1; l <= 1; l++) {
            for (int dy = 0; dy <= 3; dy++) {
                p.set(cx + ax * l, y + dy, cz + az * l);
                if (!chunkBB.isInside(p)) continue;
                BlockState s = level.getBlockState(p);
                if (s.isAir() || (s.canBeReplaced() && s.getFluidState().isEmpty())) set(level, p, fill);
            }
        }
    }

    private static boolean natural(BlockState s) {
        return s.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD) || s.is(net.minecraft.tags.BlockTags.BASE_STONE_NETHER)
                || s.is(net.minecraft.tags.BlockTags.DIRT) || s.is(net.minecraft.tags.BlockTags.SAND) || s.is(Blocks.GRAVEL)
                || BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath().endsWith("_ore");
    }

    /** the stair of the floor block (stone_bricks: stone_brick_stairs, tiles: tile_stairs), else stone brick stairs */
    private BlockState stairs() {
        var key = BuiltInRegistries.BLOCK.getKey(floor.getBlock());
        String path = key.getPath();
        for (String stem : new String[]{path, path.endsWith("s") ? path.substring(0, path.length() - 1) : path,
                path.replace("_block", "")}) {
            var b = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath(key.getNamespace(), stem + "_stairs"));
            if (b.isPresent() && b.get().defaultBlockState().hasProperty(net.minecraft.world.level.block.StairBlock.FACING)) {
                return b.get().defaultBlockState();
            }
        }
        return Blocks.STONE_BRICK_STAIRS.defaultBlockState();
    }

    /** a soul lantern in nether stone (blackstone, basalt, nether bricks, soul blocks), else a lantern */
    private Block lantern() {
        String w = BuiltInRegistries.BLOCK.getKey(wall.getBlock()).getPath();
        for (String k : new String[]{"blackstone", "basalt", "nether", "soul", "crimson", "warped"}) {
            if (w.contains(k)) return Blocks.SOUL_LANTERN;
        }
        return Blocks.LANTERN;
    }

    private boolean isLanding(int y) {
        for (int l : levels) if (y == l) return true;
        return false;
    }

    private void shell(WorldGenLevel level, BlockPos.MutableBlockPos p) {
        BlockState s = level.getBlockState(p);
        if (!s.isAir() && (s.blocksMotion() || !s.getFluidState().isEmpty())) set(level, p, wall);
    }

    private static void set(WorldGenLevel level, BlockPos p, BlockState s) {
        level.setBlock(p, s, 2);
    }
}
