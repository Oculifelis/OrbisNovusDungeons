package com.orbisnovus.dungeons;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

/**
 * Registers the variants and citadel structure types, the citadel piece, the block_swap and spawner_mobs processors and the config. The dungeons themselves are data: jigsaw pieces in
 * data/orbisnovus_dungeons/structures/, pools, structures, structure sets and biome tags in data/orbisnovus_dungeons/.
 * The settlements (castles, farms, temples, monuments, ruins, village houses) are data too, under
 * data/orbisnovus_settlements/; VillageAdditions puts the village houses into the vanilla village pools.
 */
@Mod(OrbisNovusDungeons.MOD_ID)
public class OrbisNovusDungeons {
    public static final String MOD_ID = "orbisnovus_dungeons";
    private static final DeferredRegister<StructureType<?>> TYPES = DeferredRegister.create(Registries.STRUCTURE_TYPE, MOD_ID);
    public static final RegistryObject<StructureType<VariantStructure>> VARIANTS =
            TYPES.register("variants", () -> () -> VariantStructure.CODEC);
    public static final RegistryObject<StructureType<CitadelStructure>> CITADEL =
            TYPES.register("citadel", () -> () -> CitadelStructure.CODEC);
    private static final DeferredRegister<StructurePieceType> PIECES = DeferredRegister.create(Registries.STRUCTURE_PIECE, MOD_ID);
    public static final RegistryObject<StructurePieceType> CITADEL_PIECE =
            PIECES.register("citadel_piece", () -> (StructurePieceType.StructureTemplateType) CitadelPiece::new);
    public static final RegistryObject<StructurePieceType> ENTRANCE_PIECE =
            PIECES.register("entrance", () -> (StructurePieceType) EntrancePiece::new);
    public static final RegistryObject<StructurePieceType> MEGA_PIECE =
            PIECES.register("mega", () -> (StructurePieceType) MegaPiece::new);
    private static final DeferredRegister<StructureProcessorType<?>> PROCESSORS =
            DeferredRegister.create(Registries.STRUCTURE_PROCESSOR, MOD_ID);
    public static final RegistryObject<StructureProcessorType<BlockSwap>> BLOCK_SWAP =
            PROCESSORS.register("block_swap", () -> () -> BlockSwap.CODEC);
    public static final RegistryObject<StructureProcessorType<SpawnerMobs>> SPAWNER_MOBS =
            PROCESSORS.register("spawner_mobs", () -> () -> SpawnerMobs.CODEC);

    public OrbisNovusDungeons() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        TYPES.register(modBus);
        PIECES.register(modBus);
        PROCESSORS.register(modBus);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, DungeonsConfig.SPEC);
        modBus.addListener((net.minecraftforge.fml.event.config.ModConfigEvent.Reloading e) -> DungeonsConfig.reloaded());
        MinecraftForge.EVENT_BUS.addListener(VillageAdditions::onServerAboutToStart);
        MinecraftForge.EVENT_BUS.addListener(net.minecraftforge.eventbus.api.EventPriority.HIGHEST, SpawnerLimits::onFinalizeSpawn);
        MinecraftForge.EVENT_BUS.addListener(SpawnerLimits::onServerStarted);
        modBus.addListener((net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent e) -> {
            if (DungeonsConfig.champions()) SpawnerLimits.hookChampions(MinecraftForge.EVENT_BUS);
        });
        // optional spawner mob weights, from data/<namespace>/spawner_weights/
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.AddReloadListenerEvent e) -> e.addListener(SpawnerWeights.INSTANCE));
        // arena bells and Champions support load only when on in the config
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.VanillaGameEvent e) -> {
            if (DungeonsConfig.arenaBells()) ArenaBell.onRing(e);
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.living.LivingDeathEvent e) -> {
            if (DungeonsConfig.arenaBells()) ArenaBell.onDeath(e);
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent e) -> {
            LargeSites.clear();
            SiteCheck.clear();
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.level.LevelEvent.Unload e) -> {
            if (!e.getLevel().isClientSide()) LargeSites.clear();
        });
    }
}
