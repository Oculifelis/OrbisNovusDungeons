package com.orbisnovus.dungeons;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.slf4j.Logger;

/**
 * Optional weights for the mobs of a spawner tag, read from {@code data/<namespace>/spawner_weights/<tag path>.json}:
 * {@code data/orbisnovus/spawner_weights/spawner/dungeon/tomb/crypt.json} weighs the mobs of
 * {@code #orbisnovus:spawner/dungeon/tomb/crypt}. The file is one object of mob id to whole-number weight, for
 * example {@code {"minecraft:zombie": 3, "minecraft:stray": 1}}. A mob the file leaves out weighs 1, a weight of 0
 * leaves the mob out, and a tag with no file picks every mob equally.
 */
final class SpawnerWeights implements ResourceManagerReloadListener {
    static final SpawnerWeights INSTANCE = new SpawnerWeights();
    private static final String FOLDER = "spawner_weights";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Map<String, Map<String, Integer>> weights = Map.of();

    private SpawnerWeights() {
    }

    /** the weight of a mob in a tag's pick: 1 unless a weights file says otherwise */
    static int weight(ResourceLocation tag, ResourceLocation mob) {
        Map<String, Integer> w = weights.get(tag.toString());
        if (w == null) return 1;
        Integer v = w.get(mob.toString());
        return v == null ? 1 : Math.max(0, v);
    }

    @Override
    public void onResourceManagerReload(ResourceManager manager) {
        Map<String, Map<String, Integer>> all = new HashMap<>();
        for (Map.Entry<ResourceLocation, Resource> e : manager.listResources(FOLDER, id -> id.getPath().endsWith(".json")).entrySet()) {
            String path = e.getKey().getPath();
            String tag = e.getKey().getNamespace() + ":" + path.substring(FOLDER.length() + 1, path.length() - ".json".length());
            try (Reader reader = e.getValue().openAsReader()) {
                JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                Map<String, Integer> w = new HashMap<>();
                for (Map.Entry<String, JsonElement> m : json.entrySet()) w.put(m.getKey(), m.getValue().getAsInt());
                all.put(tag, w);
            } catch (Exception ex) {
                LOGGER.warn("Spawner weights {} could not be read: {}", e.getKey(), ex.getMessage());
            }
        }
        weights = Map.copyOf(all);
        if (!all.isEmpty()) LOGGER.info("Spawner weights loaded for {} tags", all.size());
    }
}
