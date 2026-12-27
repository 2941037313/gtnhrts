package com.gtnhrts.ui.theme;

import com.google.gson.JsonParser;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 配置迁移和主题渲染使用相同的色槽定义。读取旧配置时不初始化客户端主题或材质。 */
public final class SavedPalettes {
    private SavedPalettes() {}

    static final List<String> SLOTS = List.of(
            "bg", "surface", "hover", "nav", "input", "border", "ink", "muted", "accent", "accentHover");

    public static boolean hasColors(String json, String id) {
        return read(json).containsKey(id);
    }

    static Map<String, Map<String, Integer>> read(String json) {
        if (json == null || json.isBlank()) return Map.of();
        var result = new LinkedHashMap<String, Map<String, Integer>>();
        try {
            var root = new JsonParser().parse(json);
            if (root == null || !root.isJsonObject()) return result;
            for (var entry : root.getAsJsonObject().entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                var colors = new LinkedHashMap<String, Integer>();
                var palette = entry.getValue().getAsJsonObject();
                for (String key : SLOTS) {
                    var color = palette.get(key);
                    if (color == null || !color.isJsonPrimitive()) continue;
                    try {
                        long value = Long.parseLong(color.getAsString());
                        if (value >= Integer.MIN_VALUE && value <= 0xFFFFFFFFL) colors.put(key, (int) value);
                    } catch (NumberFormatException ignored) {
                        // 单个坏色槽不影响同一份配置里的其他颜色。
                    }
                }
                if (!colors.isEmpty()) result.put(entry.getKey(), colors);
            }
        } catch (com.google.gson.JsonParseException ignored) {
            // 无法读取的原文仍留在配置文件中。
        }
        return result;
    }
}
