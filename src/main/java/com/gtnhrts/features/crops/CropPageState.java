package com.gtnhrts.features.crops;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.util.LinkedHashSet;
import java.util.Set;

/** 每个世界和维度独立保存界面选择。既不启动任务，也不改动暂停时的进度。 */
public final class CropPageState {
    private static final Gson JSON = new Gson();
    private static final String KEY = "page";
    public String target = "";
    public String main = "";
    public Set<String> parallel = new LinkedHashSet<>();
    public boolean improve = true;
    public int growth = 21, gain = 31, resistance = 1;

    public static CropPageState load(CropsFarmZoneStore store) {
        CropPageState state = null;
        try {
            state = JSON.fromJson(store.getBreeding(KEY), CropPageState.class);
        } catch (JsonParseException ignored) {}
        if (state == null) state = new CropPageState();
        if (state.target == null) state.target = "";
        if (state.parallel == null) state.parallel = new LinkedHashSet<>();
        if (store.getZone(state.main) == null) state.main = "";
        state.parallel.removeIf(id -> store.getZone(id) == null);
        state.parallel.remove(state.main);
        return state;
    }

    public void save(CropsFarmZoneStore store) {
        store.putBreeding(KEY, JSON.toJson(this));
    }

    public static void selectZone(CropsFarmZoneStore store, String id) {
        CropPageState state = load(store);
        state.main = id;
        state.parallel.remove(id);
        state.save(store);
    }
}
