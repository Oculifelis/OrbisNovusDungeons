package com.orbisnovus.dungeons.mixin;

import com.orbisnovus.dungeons.CitadelStructure;
import com.orbisnovus.dungeons.VariantStructure;
import it.unimi.dsi.fastutil.longs.Long2BooleanMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.lang.reflect.Method;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A citadel's or a variants structure's site check (biome, then a few height samples) is far cheaper than the
 * chunk-storage read the game does first for every spot a structure search asks about. Generation is deterministic,
 * so a spot the site check turns down can't hold a start in storage either: answer it without the read. Spots it
 * accepts go the game's way.
 *
 * <p>This build ships without a refmap, so every target carries both its development and its runtime (SRG) name, and
 * the private canCreateStructure is found once by its parameter types.
 */
@Mixin(StructureCheck.class)
abstract class StructureCheckMixin {
    @Shadow(remap = false, aliases = "f_197247_") @Final private Long2ObjectMap<Object2IntMap<Structure>> loadedChunks;
    @Shadow(remap = false, aliases = "f_197248_") @Final private Map<Structure, Long2BooleanMap> featureChecks;

    private static Method orbisnovus$canCreate;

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

    @Inject(method = {"checkStart", "m_226729_"}, at = @At("HEAD"), cancellable = true, remap = false)
    private void orbisnovus$siteFirst(ChunkPos pos, Structure structure, boolean requireUnreferenced,
            CallbackInfoReturnable<StructureCheckResult> cir) {
        if (!(structure instanceof CitadelStructure) && !(structure instanceof VariantStructure)) return;
        long key = pos.toLong();
        if (loadedChunks.containsKey(key)) return;
        Object self = this;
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
