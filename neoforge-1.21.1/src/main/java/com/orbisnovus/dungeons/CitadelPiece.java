package com.orbisnovus.dungeons;

import net.minecraft.core.BlockPos;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * One 16 x 16 column of a citadel. Before its template goes down it fits the world's ground: in the footprint the
 * world above the citadel's ground row is cleared and any gap under it (caves, water, a hollow) filled with the
 * citadel's fill stone, straight down to solid ground (through water to its bed) so no wall or tower stands on
 * air; in the apron the world's ground is banked up or cut down, a block per block of distance, to
 * meet the footprint's edge. The citadel's processors (the block swaps) come from its structure, looked up by id so a
 * piece saved before it was placed still gets them.
 */
public class CitadelPiece extends TemplateStructurePiece {
    private final byte[] ground;
    private final byte[] apron;
    private final BlockState fill;
    private final ResourceLocation structure;
    private boolean processors;

    public CitadelPiece(StructureTemplateManager manager, ResourceLocation template, BlockPos pos, byte[] ground, byte[] apron,
                        BlockState fill, ResourceLocation structure, List<StructureProcessor> procs) {
        super(OrbisNovusDungeons.CITADEL_PIECE.get(), 0, manager, template, template.toString(), new StructurePlaceSettings(), pos);
        this.ground = ground;
        this.apron = apron;
        this.fill = fill;
        this.structure = structure;
        procs.forEach(placeSettings::addProcessor);
        this.processors = true;
    }

    public CitadelPiece(StructureTemplateManager manager, CompoundTag tag) {
        super(OrbisNovusDungeons.CITADEL_PIECE.get(), tag, manager, id -> new StructurePlaceSettings());
        this.ground = tag.contains("G") ? tag.getByteArray("G") : new byte[256];
        this.apron = tag.contains("A") ? tag.getByteArray("A") : new byte[256];
        this.fill = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(tag.contains("Fill") ? tag.getString("Fill") : "minecraft:stone")).defaultBlockState();
        this.structure = tag.contains("Structure") ? ResourceLocation.tryParse(tag.getString("Structure")) : null;
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        super.addAdditionalSaveData(context, tag);
        tag.putByteArray("G", ground);
        tag.putByteArray("A", apron);
        tag.putString("Fill", BuiltInRegistries.BLOCK.getKey(fill.getBlock()).toString());
        if (structure != null) tag.putString("Structure", structure.toString());
    }

    @Override
    protected void handleDataMarker(String marker, BlockPos pos, net.minecraft.world.level.ServerLevelAccessor level,
                                    RandomSource random, BoundingBox chunkBB) {
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structureManager, ChunkGenerator generator,
                            RandomSource random, BoundingBox chunkBB, ChunkPos chunkPos, BlockPos referencePos) {
        if (!processors) {
            processors = true;
            if (structure != null && level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(structure) instanceof CitadelStructure c) {
                c.processors().forEach(placeSettings::addProcessor);
            }
        }
        BlockPos o = templatePosition;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int minY = level.getMinBuildHeight();
        for (int x = Math.max(chunkBB.minX(), o.getX()); x <= Math.min(chunkBB.maxX(), o.getX() + 15); x++) {
            for (int z = Math.max(chunkBB.minZ(), o.getZ()); z <= Math.min(chunkBB.maxZ(), o.getZ() + 15); z++) {
                int i = (z - o.getZ()) * 16 + (x - o.getX());
                int g = o.getY() + (ground[i] & 255), d = apron[i] & 255;
                int top = Heights.placed(level, Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
                int surf = Heights.placed(level, Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                if (d == 0) {
                    for (int y = top; y > g; y--) {
                        if (!level.getBlockState(p.set(x, y, z)).isAir()) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                    }
                    // the foundations go straight down to solid ground, however far it falls away, and through water to its bed
                    for (int y = g; y > minY && open(level.getBlockState(p.set(x, y, z))); y--) {
                        level.setBlock(p, fill, 2);
                    }
                    continue;
                }
                // a tree's trunk or leaves are no ground: the apron reads the ground under them
                while (surf > minY && isTree(level.getBlockState(p.set(x, surf, z)))) surf--;
                BlockState topState = level.getBlockState(p.set(x, surf, z));
                BlockState under = topState.is(BlockTags.DIRT) ? Blocks.DIRT.defaultBlockState()
                        : topState.is(BlockTags.SAND) || topState.is(BlockTags.TERRACOTTA) || topState.is(BlockTags.BASE_STONE_OVERWORLD) ? topState
                        : Blocks.DIRT.defaultBlockState();
                if (!topState.blocksMotion()) topState = Blocks.GRASS_BLOCK.defaultBlockState();
                if (surf < g - d + 1) {
                    // low side: an earth bank falling a block per block away from the footprint
                    int bank = g - d + 1;
                    for (int y = surf + 1; y < bank; y++) level.setBlock(p.set(x, y, z), under, 2);
                    level.setBlock(p.set(x, bank, z), topState, 2);
                } else if (surf > g + d) {
                    // high side: the slope cut back, a block up per block out
                    int cut = g + d;
                    for (int y = top; y > cut; y--) {
                        if (!level.getBlockState(p.set(x, y, z)).isAir()) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                    }
                    level.setBlock(p.set(x, cut, z), topState, 2);
                }
            }
        }
        super.postProcess(level, structureManager, generator, random, chunkBB, chunkPos, referencePos);
        BoundingBox bb = getBoundingBox();
        Plants.clear(level, new BoundingBox(bb.minX(), bb.minY() - 4, bb.minZ(), bb.maxX(), bb.maxY() + 4, bb.maxZ()), chunkBB);
    }

    private static boolean open(BlockState s) {
        return s.isAir() || s.canBeReplaced() || !s.getFluidState().isEmpty();
    }

    private static boolean isTree(BlockState s) {
        return s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES);
    }
}
