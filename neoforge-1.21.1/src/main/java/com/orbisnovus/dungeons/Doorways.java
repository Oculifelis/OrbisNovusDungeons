package com.orbisnovus.dungeons;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * Doorways no piece joined. The dungeon pools have no end pieces (their fallback is empty), so a jigsaw that found no
 * room to join (the depth limit, or another piece in the way) leaves its doorway open onto the ground. Each such
 * doorway gets a seal (MegaPiece.seal), placed after its piece, that walls it up where it opens onto solid ground.
 */
final class Doorways {
    private record Door(StructurePiece piece, BlockPos pos, Direction out) {
    }

    private Doorways() {
    }

    /** the pieces, then a seal for every side doorway no other piece joined; jigsaws named skip are markers, not doors */
    static List<StructurePiece> sealed(StructureTemplateManager mgr, List<StructurePiece> pieces, ResourceLocation skip) {
        Map<BlockPos, List<Door>> at = new HashMap<>();
        List<Door> doors = new ArrayList<>();
        for (StructurePiece piece : pieces) {
            if (!(piece instanceof PoolElementStructurePiece sp)) continue;
            for (StructureTemplate.StructureBlockInfo j : sp.getElement().getShuffledJigsawBlocks(mgr, sp.getPosition(),
                    sp.getRotation(), RandomSource.create(0))) {
                Direction out = JigsawBlock.getFrontFacing(j.state());
                if (out.getAxis().isVertical() || (skip != null && j.nbt() != null && skip.equals(ResourceLocation.tryParse(j.nbt().getString("name"))))) continue;
                Door d = new Door(piece, j.pos(), out);
                doors.add(d);
                at.computeIfAbsent(d.pos(), k -> new ArrayList<>()).add(d);
            }
        }
        List<StructurePiece> all = new ArrayList<>(pieces);
        for (Door d : doors) {
            boolean joined = false;
            for (Door o : at.getOrDefault(d.pos().relative(d.out()), List.of())) {
                if (o.piece() != d.piece() && o.out() == d.out().getOpposite()) {
                    joined = true;
                    break;
                }
            }
            if (!joined) all.add(MegaPiece.seal(d.pos(), d.out()).anchoredTo(d.piece()));
        }
        return all;
    }
}
