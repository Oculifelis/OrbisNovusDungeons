package com.orbisnovus.dungeons;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

final class TrialChamberSites {
    private static final ResourceLocation COPPER = ResourceLocation.parse("orbisnovus_dungeons:copper_works");
    private static final ResourceLocation HUGE = ResourceLocation.parse("orbisnovus_dungeons:copper_works_huge");
    private static final ResourceLocation TRIAL = ResourceLocation.parse("minecraft:trial_chambers");
    // Vanilla references starts within eight chunks of the chunk being decorated.
    private static final int REFERENCE_RADIUS = 8;
    private static volatile boolean enabled;

    static void onServerAboutToStart(ServerAboutToStartEvent event) {
        var server = event.getServer();
        Path marker = server.getWorldPath(LevelResource.ROOT).resolve("data/orbisnovus_dungeons/copper_works_layout_v2");
        if (!Files.isRegularFile(marker) && !server.getWorldData().overworldData().isInitialized()) {
            try {
                Files.createDirectories(marker.getParent());
                Files.createFile(marker);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not record Copper Works placement for this world", e);
            }
        }
        enabled = Files.isRegularFile(marker);
    }

    static Optional<GenerationStub> check(Structure structure, GenerationContext ctx, GenerationStub stub) {
        if (!enabled) return Optional.of(stub);
        var structures = ctx.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var id = structures.getKey(structure);
        if (!COPPER.equals(id) && !HUGE.equals(id)) return Optional.of(stub);
        if (!(structures.get(TRIAL) instanceof JigsawStructure trial)) return Optional.of(stub);

        List<StructurePiece> pieces = stub.getPiecesBuilder().build().pieces();
        if (pieces.isEmpty()) return Optional.empty();
        var bounds = BoundingBox.encapsulatingBoxes(pieces.stream().map(StructurePiece::getBoundingBox).toList()).orElseThrow();
        for (var set : ctx.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)) {
            if (ctx.chunkGenerator() instanceof FlatLevelSource flat && flat.settings().structureOverrides().isPresent()
                    && flat.settings().structureOverrides().get().stream().noneMatch(holder -> holder.value() == set)) continue;
            if (!(set.placement() instanceof RandomSpreadStructurePlacement spread)
                    || set.structures().stream().noneMatch(entry -> entry.structure().value() == trial)) continue;
            int spacing = spread.spacing();
            int minX = Math.floorDiv((bounds.minX() >> 4) - REFERENCE_RADIUS, spacing);
            int maxX = Math.floorDiv((bounds.maxX() >> 4) + REFERENCE_RADIUS, spacing);
            int minZ = Math.floorDiv((bounds.minZ() >> 4) - REFERENCE_RADIUS, spacing);
            int maxZ = Math.floorDiv((bounds.maxZ() >> 4) + REFERENCE_RADIUS, spacing);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    var chunk = spread.getPotentialStructureChunk(ctx.seed(), x * spacing, z * spacing);
                    if (!maybeBiome(ctx, trial, chunk)) continue;   // the cheap biome look before laying out a whole chamber
                    var at = new GenerationContext(ctx.registryAccess(), ctx.chunkGenerator(), ctx.biomeSource(),
                            ctx.randomState(), ctx.structureTemplateManager(), ctx.seed(), chunk, ctx.heightAccessor(),
                            trial.biomes()::contains);
                    var chamber = trial.findValidGenerationPoint(at);
                    if (chamber.isEmpty()) continue;
                    for (var room : chamber.get().getPiecesBuilder().build().pieces()) {
                        var box = room.getBoundingBox();
                        if (bounds.intersects(box) && pieces.stream().anyMatch(p -> p.getBoundingBox().intersects(box))) {
                            return Optional.empty();
                        }
                    }
                }
            }
        }
        return Optional.of(new GenerationStub(stub.position(), builder -> pieces.forEach(builder::addPiece)));
    }

    /** whether the chamber's biomes are anywhere down its start column (-40 to -20, its start heights) */
    private static boolean maybeBiome(GenerationContext ctx, JigsawStructure trial, net.minecraft.world.level.ChunkPos chunk) {
        int qx = QuartPos.fromBlock(chunk.getMiddleBlockX()), qz = QuartPos.fromBlock(chunk.getMiddleBlockZ());
        var sampler = ctx.randomState().sampler();
        for (int y = -40; y <= -20; y += 4) {
            if (trial.biomes().contains(ctx.biomeSource().getNoiseBiome(qx, QuartPos.fromBlock(y), qz, sampler))) return true;
        }
        return false;
    }

    private TrialChamberSites() {}
}
