package com.orbisnovus.dungeons.mixin;

import com.orbisnovus.dungeons.CitadelStructure;
import com.orbisnovus.dungeons.VariantStructure;
import it.unimi.dsi.fastutil.longs.Long2BooleanMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A citadel's or a variants structure's site check (biome, then a few height samples) is far cheaper than the chunk-storage read the game does
 * first for every spot a structure search asks about: one region-file read per spot, about 5000 of them for a
 * /locate whose nearest citadel is 50 km off. The read is skipped only where storage can't hold the chunk at all
 * (its region file doesn't exist) and the site check turns the spot down. A saved chunk always goes the game's way,
 * so starts saved before an update, a config change or a /place are still found.
 */
@Mixin(StructureCheck.class)
abstract class StructureCheckMixin {
    @Shadow @Final private Long2ObjectMap<Object2IntMap<Structure>> loadedChunks;
    @Shadow @Final private Map<Structure, Long2BooleanMap> featureChecks;
    @Shadow @Final private long seed;
    @Shadow @Final private ChunkScanAccess storageAccess;

    @Shadow
    protected abstract boolean canCreateStructure(ChunkPos pos, Structure structure);

    @Inject(method = "checkStart", at = @At("HEAD"), cancellable = true)
    private void orbisnovus$siteFirst(ChunkPos pos, Structure structure, StructurePlacement placement,
            boolean requireUnreferenced, CallbackInfoReturnable<StructureCheckResult> cir) {
        if (!(structure instanceof CitadelStructure) && !(structure instanceof VariantStructure)) return;
        long key = pos.pack();
        if (loadedChunks.containsKey(key) || mayBeSaved(pos)) return;
        if (!placement.applyAdditionalChunkRestrictions(pos.x(), pos.z(), seed)
                || !featureChecks.computeIfAbsent(structure, k -> new Long2BooleanOpenHashMap())
                        .computeIfAbsent(key, k -> canCreateStructure(pos, structure))) {
            cir.setReturnValue(StructureCheckResult.START_NOT_PRESENT);
        }
    }

    /** True unless the chunk's region file is missing, so storage can't hold a start for it. */
    private boolean mayBeSaved(ChunkPos pos) {
        if (!(storageAccess instanceof IOWorker worker)) return true;
        Path folder = ((RegionFileStorageAccess) (Object) ((IOWorkerAccess) (Object) worker).orbisnovus$storage()).orbisnovus$folder();
        return Files.exists(folder.resolve("r." + (pos.x() >> 5) + "." + (pos.z() >> 5) + ".mca"));
    }
}
