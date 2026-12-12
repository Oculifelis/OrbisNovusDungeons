package com.orbisnovus.dungeons;

import java.util.List;
import net.minecraftforge.common.ForgeConfigSpec;

/** config/orbisnovus_dungeons-common.toml: which block sets the dungeons may use, and the village houses. */
public final class DungeonsConfig {
    public static final ForgeConfigSpec SPEC;
    private static final ForgeConfigSpec.BooleanValue MOD_SETS;
    private static final ForgeConfigSpec.ConfigValue<List<? extends String>> DISABLED;
    private static final ForgeConfigSpec.ConfigValue<String> VILLAGE_HOUSES;
    private static final ForgeConfigSpec.IntValue VILLAGE_WEIGHT;
    private static final ForgeConfigSpec.BooleanValue CASTLE_SWAPS;
    private static final ForgeConfigSpec.BooleanValue CITADELS;
    private static final ForgeConfigSpec.BooleanValue GIANTS_DESK;
    private static final ForgeConfigSpec.ConfigValue<String> SPAWNER_MOBS;
    private static final ForgeConfigSpec.BooleanValue GUARD_ROOM_ELITES;
    private static final ForgeConfigSpec.IntValue SPAWNER_MAX_HEALTH;
    private static final ForgeConfigSpec.DoubleValue SPAWNER_MAX_DAMAGE;
    private static final ForgeConfigSpec.BooleanValue ARENA_BELLS;
    private static final ForgeConfigSpec.BooleanValue CHAMPIONS;
    /** The spawner_mobs default: "regular", "mods", "vanilla" or "fixed". */
    static final String SPAWNER_MOBS_DEFAULT = "regular";

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        MOD_SETS = b.comment("Build dungeons from installed building mods' blocks: each material (wall, floor, trim, ...) takes",
                        "the best-fitting block of any installed mod, so one dungeon can mix several mods.",
                        "Off: dungeons stay vanilla.")
                .define("mod_sets", true);
        DISABLED = b.comment("Mods whose blocks the dungeons and castles never use, by mod id (e.g. \"twilightforest\"), or \"vanilla\".",
                        "A dungeon whose every set is off doesn't generate.")
                .defineListAllowEmpty(List.of("disabled_sets"), List::of, o -> o instanceof String);
        VILLAGE_HOUSES = b.comment("Orbis Novus houses in vanilla villages: \"add\" beside the vanilla houses, \"replace\" them, or \"off\".")
                .define("village_houses", "add", o -> o instanceof String s && List.of("add", "replace", "off").contains(s));
        VILLAGE_WEIGHT = b.comment("How much more often the added houses are picked (multiplies their pool weights).")
                .defineInRange("village_weight", 1, 1, 20);
        CASTLE_SWAPS = b.comment("Castles built from a loaded building mod's stone and wood (the first of its sets that is on above).",
                        "Off: castles stay vanilla.")
                .define("castle_block_swaps", true);
        CITADELS = b.comment("Walled citadels (a castle with its town, about 180 blocks across) in the world. Rare: about one per 1,200 blocks.")
                .define("citadels", true);
        GIANTS_DESK = b.comment("The Giant's Desk wonder, off unless turned on.")
                .define("giants_desk", false);
        SPAWNER_MOBS = b.comment("Which mobs the structure spawners spawn. Default: \"regular\".",
                        "\"regular\" (the default): regular vanilla mobs, one picked per spawner from its entity tag (orbisnovus:spawner/...).",
                        "Only guard rooms, a few rooms in the bigger dungeons, may hold a champion or mini-boss (see guard_room_elites).",
                        "\"mods\": a mob picked per spawner from its entity tag, monsters of installed mob mods included.",
                        "\"vanilla\": the same tags, vanilla mobs only, guard rooms included.",
                        "\"fixed\": every spawner keeps the vanilla mob it was built with, the same in every copy of a structure,",
                        "so Just Enough Structures or a datapack's structure files can change it. Tags are not used.",
                        "Bosses never come from a structure spawner, whatever the setting.",
                        "Applies to new chunks only. Spawners already in the world stay as they are.")
                .define("spawner_mobs", SPAWNER_MOBS_DEFAULT, o -> o instanceof String s && List.of("regular", "mods", "vanilla", "fixed").contains(s));
        GUARD_ROOM_ELITES = b.comment("Guard-room spawners may hold a champion or mini-boss from their elite tag (orbisnovus:spawner/elite/...),",
                        "above the health and damage limits below. Bosses never. Default: true.",
                        "Used by the regular, mods and vanilla settings. Off: guard rooms keep to the same limits as every other spawner.")
                .define("guard_room_elites", true);
        SPAWNER_MAX_HEALTH = b.comment("Highest max health a structure spawner mob may have. Stronger mobs are not picked. 0 turns the limit off.",
                        "A zombie has 20, an iron golem 100. Mini-bosses in #orbisnovus:spawner_blocked are picked only in guard rooms (guard_room_elites),",
                        "and the bosses tag never.",
                        "Applies to every spawner_mobs setting, in new chunks only.")
                .defineInRange("spawner_max_health", 40, 0, 1024);
        SPAWNER_MAX_DAMAGE = b.comment("Highest attack damage a structure spawner mob may have. Stronger mobs are not picked. 0 turns the limit off.",
                        "A zombie deals 3, a vindicator 5. Applies to every spawner_mobs setting, in new chunks only.",
                        "A spawner whose mob is a boss, a mini-boss or over these limits is taken out, and the log names the mob, why and where.",
                        "With \"fixed\" that includes mobs another mod (such as Just Enough Structures) puts in a spawner.")
                .defineInRange("spawner_max_damage", 10.0, 0.0, 1024.0);
        b.push("features");
        ARENA_BELLS = b.comment("Arena bells. Ringing the bell in an arena calls its foe, and a win pays the reward.",
                        "Off: the arena bells are plain bells and this part of the mod never loads.")
                .define("arena_bells", true);
        b.pop();
        b.push("compat");
        CHAMPIONS = b.comment("Champions support. Mobs from structure spawners never roll as champions.",
                        "Off, or without Champions installed, this module never loads.")
                .define("champions", true);
        b.pop();
        SPEC = b.build();
    }

    private DungeonsConfig() {
    }

    /** bumped when the config file is reloaded, so cached reads (block swap sets) are worked out again */
    static volatile int generation;

    static void reloaded() {
        generation++;
    }

    static String villageHouses() {
        return SPEC.isLoaded() ? VILLAGE_HOUSES.get() : "add";
    }

    static int villageWeight() {
        return SPEC.isLoaded() ? VILLAGE_WEIGHT.get() : 1;
    }

    static boolean castleBlockSwaps() {
        return !SPEC.isLoaded() || CASTLE_SWAPS.get();
    }

    static boolean citadels() {
        return !SPEC.isLoaded() || CITADELS.get();
    }

    static String spawnerMobs() {
        return SPEC.isLoaded() ? SPAWNER_MOBS.get() : SPAWNER_MOBS_DEFAULT;
    }

    static boolean guardRoomElites() {
        return !SPEC.isLoaded() || GUARD_ROOM_ELITES.get();
    }

    static int spawnerMaxHealth() {
        return SPEC.isLoaded() ? SPAWNER_MAX_HEALTH.get() : 40;
    }

    static double spawnerMaxDamage() {
        return SPEC.isLoaded() ? SPAWNER_MAX_DAMAGE.get() : 10.0;
    }

    static boolean giantsDesk() {
        return SPEC.isLoaded() && GIANTS_DESK.get();
    }

    static boolean setEnabled(String set) {
        if (!SPEC.isLoaded()) return true;
        if (!"vanilla".equals(set) && !MOD_SETS.get()) return false;
        return !DISABLED.get().contains(set);
    }

    static boolean arenaBells() {
        return !SPEC.isLoaded() || ARENA_BELLS.get();
    }

    static boolean champions() {
        return !SPEC.isLoaded() || CHAMPIONS.get();
    }
}
