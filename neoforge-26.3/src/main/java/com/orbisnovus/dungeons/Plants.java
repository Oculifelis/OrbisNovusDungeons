package com.orbisnovus.dungeons;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Grass, flowers and saplings a structure left standing on nothing. A neighbouring chunk's features can plant into
 * this chunk before its structures are placed, and then a piece's air, a cut slope or a bank takes the ground from
 * under them. After the pieces are placed, every plant in the area (this chunk's part of it) that can't survive where
 * it is goes; a waterlogged one leaves its water. Columns run bottom up, so the top half of a tall plant goes with its
 * bottom half.
 */
final class Plants {
    private Plants() {
    }

    static void clear(WorldGenLevel level, BoundingBox area, BoundingBox chunkBox) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int y0 = Math.max(level.getMinY(), area.minY());
        for (int x = Math.max(area.minX(), chunkBox.minX()); x <= Math.min(area.maxX(), chunkBox.maxX()); x++) {
            for (int z = Math.max(area.minZ(), chunkBox.minZ()); z <= Math.min(area.maxZ(), chunkBox.maxZ()); z++) {
                int y1 = Math.min(area.maxY(), Heights.placed(level, Heightmap.Types.WORLD_SURFACE_WG, x, z));
                for (int y = y0; y <= y1; y++) {
                    BlockState s = level.getBlockState(p.set(x, y, z));
                    if (s.getBlock() instanceof VegetationBlock && !s.canSurvive(level, p)) {
                        level.setBlock(p, s.getFluidState().createLegacyBlock(), 2);
                    }
                }
            }
        }
    }
}
