package com.orbisnovus.dungeons;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.neoforged.neoforge.common.world.PieceBeardifierModifier;

/**
 * The surface building over a dungeon's stair or shaft. The dungeon below buries itself in terrain ("encapsulate"), but
 * the building stands on the ground as it is: without this the terrain is raised into a box round it, a block of earth
 * standing out of water or off a slope. Saved under its own type so it stays out of the burying after a reload.
 */
public class EntrancePiece extends PoolElementStructurePiece implements PieceBeardifierModifier {
    public EntrancePiece(StructureTemplateManager mgr, StructurePoolElement element, BlockPos pos, int groundLevelDelta,
                         Rotation rot, BoundingBox box, LiquidSettings liquid) {
        super(mgr, element, pos, groundLevelDelta, rot, box, liquid);
    }

    public EntrancePiece(StructurePieceSerializationContext context, CompoundTag tag) {
        super(context, tag);
    }

    @Override
    public StructurePieceType getType() {
        return OrbisNovusDungeons.ENTRANCE_PIECE.get();
    }

    @Override
    public BoundingBox getBeardifierBox() {
        return getBoundingBox();
    }

    @Override
    public TerrainAdjustment getTerrainAdjustment() {
        return TerrainAdjustment.NONE;
    }
}
