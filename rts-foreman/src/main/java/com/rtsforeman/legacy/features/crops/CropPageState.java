package com.rtsforeman.legacy.features.crops;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 每个世界和维度独立保存界面选择。既不启动任务，也不改动暂停时的进度。 */
public final class CropPageState {
    private static final Gson JSON = new Gson();
    private static final String KEY = "page";
    public String target = "";
    public String main = "";
    public Set<String> parallel = new LinkedHashSet<>();
    public enum Mode {
        SEED("获取新品种"), IMPROVE("杂交并提属性"), BULK("批量繁殖"), LEVEL("仅提属性");
        public final String label;
        Mode(String label) { this.label = label; }
    }

    // 兼容旧世界的 improve 选项。新世界默认只取种，不强制继续提属性。
    public boolean improve;
    public Mode mode;
    public int amount = 8;

    public Mode selectedMode() { return mode != null ? mode : improve ? Mode.IMPROVE : Mode.SEED; }
    public void selectMode(Mode value) {
        mode = value;
        improve = value == Mode.IMPROVE;
    }
    public int growth = 21, gain = 31, resistance = 1;

    public static CropPageState load(CropsFarmZoneStore store) {
        CropPageState state = null;
        try {
            state = JSON.fromJson(store.getBreeding(KEY), CropPageState.class);
        } catch (JsonParseException ignored) {}
        if (state == null) state = new CropPageState();
        state.growth = CropBreeding.clampGrowth(state.growth);
        state.amount = Math.max(1, Math.min(64, state.amount));
        if (state.target == null) state.target = "";
        if (state.parallel == null) state.parallel = new LinkedHashSet<>();
        if (store.getZone(state.main) == null) state.main = "";
        state.parallel.removeIf(id -> store.getZone(id) == null);
        state.parallel.remove(state.main);
        state.promoteFirst();
        return state;
    }

    public void save(CropsFarmZoneStore store) {
        store.putBreeding(KEY, JSON.toJson(this));
    }

    public boolean uses(String id) {
        return id != null && (id.equals(main) || parallel.contains(id));
    }

    private void promoteFirst() {
        if (main.isEmpty() && !parallel.isEmpty()) {
            main = parallel.iterator().next();
            parallel.remove(main);
        }
    }

    public void toggle(String id) {
        if (id == null || id.isEmpty()) return;
        if (id.equals(main)) main = "";
        else if (!parallel.remove(id)) parallel.add(id);
        promoteFirst();
    }

    public List<CropsFarmZone> fields(CropsFarmZoneStore store) {
        List<CropsFarmZone> out = new ArrayList<>();
        if (!main.isEmpty()) out.add(store.getZone(main));
        for (String id : parallel) if (!id.equals(main)) out.add(store.getZone(id));
        return out.contains(null) ? List.of() : List.copyOf(out);
    }

    /** 新画的田加入授权范围，同时保留此前勾选的田。 */
    public static void addField(CropsFarmZoneStore store, String id) {
        CropPageState state = load(store);
        if (!state.main.isEmpty() && !state.main.equals(id)) state.parallel.add(state.main);
        state.main = id;
        state.parallel.remove(id);
        state.save(store);
    }

    public static void selectZone(CropsFarmZoneStore store, String id) {
        CropPageState state = load(store);
        state.main = id;
        state.parallel.remove(id);
        state.save(store);
    }
}
