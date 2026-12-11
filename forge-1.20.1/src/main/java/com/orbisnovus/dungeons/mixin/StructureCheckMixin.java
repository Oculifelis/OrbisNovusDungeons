package com.orbisnovus.dungeons.mixin;

import com.orbisnovus.dungeons.CitadelStructure;
import com.orbisnovus.dungeons.VariantStructure;
import it.unimi.dsi.fastutil.longs.Long2BooleanMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A citadel's or a variants structure's site check (biome, then a few height samples) is far cheaper than the
 * chunk-storage read the game does first for every spot a structure search asks about: one region-file read per spot.
 * The read is skipped only where storage can't hold the chunk at all (its region file doesn't exist) and the site
 * check turns the spot down. A saved chunk always goes the game's way, so starts saved before an update, a config
 * change or a /place are still found.
 *
 * <p>This build ships without a refmap, so every target carries both its development and its runtime (SRG) name, and
 * the private canCreateStructure is found once by its parameter types. The loadedChunks, featureChecks and storage fields are
 * read by reflection under their SRG names (Forge maps them to the dev names too), not through aliased shadows: Mixin
 * refuses an alias once another mod's access transformer makes the field public, which stops the game at startup.
 */
@Mixin(StructureCheck.class)
abstract class StructureCheckMixin {
    private static final Field orbisnovus$loadedChunks =
            ObfuscationReflectionHelper.findField(StructureCheck.class, "f_197247_");
    private static final Field orbisnovus$featureChecks =
            ObfuscationReflectionHelper.findField(StructureCheck.class, "f_197248_");

    private static final Field orbisnovus$storageAccess =
            ObfuscationReflectionHelper.findField(StructureCheck.class, "f_197237_");
    private static final Field orbisnovus$ioStorage = ObfuscationReflectionHelper.findField(IOWorker.class, "f_63518_");
    private static final Field orbisnovus$folder = ObfuscationReflectionHelper.findField(RegionFileStorage.class, "f_63700_");
    private static Method orbisnovus$canCreate;

    /** whether storage may hold this chunk: false only when its region file doesn't exist */
    private boolean orbisnovus$mayBeSaved(ChunkPos pos) {
        try {
            if (orbisnovus$storageAccess.get(this) instanceof IOWorker io
                    && orbisnovus$ioStorage.get(io) instanceof RegionFileStorage storage
                    && orbisnovus$folder.get(storage) instanceof Path folder) {
                return Files.exists(folder.resolve("r." + (pos.x >> 5) + "." + (pos.z >> 5) + ".mca"));
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
            // can't tell: the game's own read decides
        }
        return true;
    }

    private static Method orbisnovus$canCreate() {
        Method m = orbisnovus$canCreate;
        if (m == null) {
            for (Method c : StructureCheck.class.getDeclaredMethods()) {
                Class<?>[] p = c.getParameterTypes();
                if (c.getReturnType() == boolean.class && p.length == 2 && p[0] == ChunkPos.class
                        && p[1] == Structure.class) {
                    c.setAccessible(true);
                    m = c;
                    break;
                }
            }
            if (m == null) throw new IllegalStateException("StructureCheck.canCreateStructure not found");
            orbisnovus$canCreate = m;
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    @Inject(method = {"checkStart", "m_226729_"}, at = @At("HEAD"), cancellable = true, remap = false)
    private void orbisnovus$siteFirst(ChunkPos pos, Structure structure, boolean requireUnreferenced,
            CallbackInfoReturnable<StructureCheckResult> cir) {
        if (!(structure instanceof CitadelStructure) && !(structure instanceof VariantStructure)) return;
        long key = pos.toLong();
        Object self = this;
        Long2ObjectMap<Object2IntMap<Structure>> loadedChunks;
        Map<Structure, Long2BooleanMap> featureChecks;
        try {
            loadedChunks = (Long2ObjectMap<Object2IntMap<Structure>>) orbisnovus$loadedChunks.get(self);
            featureChecks = (Map<Structure, Long2BooleanMap>) orbisnovus$featureChecks.get(self);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        if (loadedChunks.containsKey(key) || orbisnovus$mayBeSaved(pos)) return;
        boolean ok = featureChecks.computeIfAbsent(structure, k -> new Long2BooleanOpenHashMap())
                .computeIfAbsent(key, k -> {
                    try {
                        return (Boolean) orbisnovus$canCreate().invoke(self, pos, structure);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                });
        if (!ok) cir.setReturnValue(StructureCheckResult.START_NOT_PRESENT);
    }
}
