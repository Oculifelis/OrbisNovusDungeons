package com.orbisnovus.dungeons;

import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers the variants and citadel structure types, the citadel piece, the castles' block_swap and the spawner_mobs processors and the config. The dungeons themselves are data: jigsaw pieces in
 * data/orbisnovus_dungeons/structure/, pools, structures, structure sets and biome tags in data/orbisnovus_dungeons/.
 * The settlements (castles, farms, temples, monuments, ruins, village houses) are data too, under
 * data/orbisnovus_settlements/; VillageAdditions puts the village houses into the vanilla village pools.
 */
@Mod(OrbisNovusDungeons.MOD_ID)
public class OrbisNovusDungeons {
    public static final String MOD_ID = "orbisnovus_dungeons";
    private static final DeferredRegister<StructureType<?>> TYPES = DeferredRegister.create(Registries.STRUCTURE_TYPE, MOD_ID);
    public static final Supplier<StructureType<VariantStructure>> VARIANTS =
            TYPES.register("variants", () -> () -> VariantStructure.CODEC);
    public static final Supplier<StructureType<CitadelStructure>> CITADEL =
            TYPES.register("citadel", () -> () -> CitadelStructure.CODEC);
    private static final DeferredRegister<StructurePieceType> PIECES = DeferredRegister.create(Registries.STRUCTURE_PIECE, MOD_ID);
    public static final Supplier<StructurePieceType> CITADEL_PIECE =
            PIECES.register("citadel_piece", () -> (StructurePieceType.StructureTemplateType) CitadelPiece::new);
    public static final Supplier<StructurePieceType> ENTRANCE_PIECE =
            PIECES.register("entrance", () -> (StructurePieceType) EntrancePiece::new);
    public static final Supplier<StructurePieceType> MEGA_PIECE =
            PIECES.register("mega", () -> (StructurePieceType) MegaPiece::new);
    private static final DeferredRegister<StructureProcessorType<?>> PROCESSORS =
            DeferredRegister.create(Registries.STRUCTURE_PROCESSOR, MOD_ID);
    public static final Supplier<StructureProcessorType<BlockSwap>> BLOCK_SWAP =
            PROCESSORS.register("block_swap", () -> () -> BlockSwap.CODEC);
    public static final Supplier<StructureProcessorType<SpawnerMobs>> SPAWNER_MOBS =
            PROCESSORS.register("spawner_mobs", () -> () -> SpawnerMobs.CODEC);

    public OrbisNovusDungeons(IEventBus modBus, ModContainer container) {
        TYPES.register(modBus);
        PIECES.register(modBus);
        PROCESSORS.register(modBus);
        container.registerConfig(ModConfig.Type.COMMON, DungeonsConfig.SPEC);
        modBus.addListener((net.neoforged.fml.event.config.ModConfigEvent.Reloading e) -> DungeonsConfig.reloaded());
        NeoForge.EVENT_BUS.addListener(VillageAdditions::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(TrialChamberSites::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.HIGHEST, SpawnerLimits::onFinalizeSpawn);
        NeoForge.EVENT_BUS.addListener(SpawnerLimits::onServerStarted);
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent e) -> {
            if (DungeonsConfig.champions()) SpawnerLimits.hookChampions(NeoForge.EVENT_BUS);
        });
        // optional spawner mob weights, from data/<namespace>/spawner_weights/
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.AddServerReloadListenersEvent e) ->
                e.addListener(net.minecraft.resources.Identifier.fromNamespaceAndPath(MOD_ID, "spawner_weights"), SpawnerWeights.INSTANCE));
        // arena bells and Champions support load only when on in the config
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.VanillaGameEvent e) -> {
            if (DungeonsConfig.arenaBells()) ArenaBell.onRing(e);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingDeathEvent e) -> {
            if (DungeonsConfig.arenaBells()) ArenaBell.onDeath(e);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppedEvent e) -> {
            LargeSites.clear();
            SiteCheck.clear();
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Unload e) -> {
            if (!e.getLevel().isClientSide()) LargeSites.clear();
        });
    }
}
