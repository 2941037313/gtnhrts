package com.gtnhrts.production.recipe;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.gtnhrts.GtnhRtsMod;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 每个世界一份样板库。规划只读每个产物的首选做法，样板页还可以使用同产物的其他做法。 */
final class RecipePatterns {
    private static final Gson JSON = new Gson();
    private static final Type PINS = new TypeToken<Map<String, String>>() {}.getType();
    private static final int VERSION = 2;

    // 同一次原子替换保存手选、旧版同产物的另一种做法、NEI 快照和手动删除记录。
    // 旧 .pins.json 留作备份。只有旧格式才读取它，防止删掉的样板在重进世界时复活。
    private static final class Data {
        int version = VERSION;
        Map<String, String> local = new LinkedHashMap<>();
        Map<String, String> alternatives = new LinkedHashMap<>();
        Map<String, String> nei = new LinkedHashMap<>();
        Map<String, String> dismissed = new LinkedHashMap<>();

        Data() {}
        Data(Data other) {
            local.putAll(other.local);
            alternatives.putAll(other.alternatives);
            nei.putAll(other.nei);
            dismissed.putAll(other.dismissed);
        }

        void put(String key, String pin) {
            String previous = local.put(key, pin);
            if (same(pin, alternatives.get(key))) {
                if (previous == null || same(pin, previous)) alternatives.remove(key);
                else alternatives.put(key, previous);
            }
        }
    }

    private File file;
    private boolean readable = true;
    private Data data = new Data();
    private Map<String, String> defaults = Map.of();
    private List<ProductionQueue.Pattern> choices = List.of();
    private final Runnable changed;

    RecipePatterns(Runnable changed) { this.changed = changed; }

    Map<String, String> defaults() { return defaults; }
    List<ProductionQueue.Pattern> choices() { return choices; }
    Map<String, String> local() { return Collections.unmodifiableMap(data.local); }

    void load(File world) {
        file = world == null ? null : new File(world.getParentFile(), world.getName() + ".patterns.json");
        readable = true;
        Data next = new Data();
        if (file != null) {
            try {
                JsonObject saved = read(file);
                if (saved.has("version")) {
                    Data stored = JSON.fromJson(saved, Data.class);
                    if (stored.version != VERSION) throw new IOException("Unsupported pattern version " + stored.version);
                    validate(stored.local);
                    validate(stored.alternatives);
                    validate(stored.nei);
                    validate(stored.dismissed);
                    next = stored;
                } else {
                    next.local.putAll(legacy(saved));
                    File old = new File(world.getParentFile(), world.getName() + ".pins.json");
                    if (old.exists()) {
                        for (var entry : legacy(read(old)).entrySet()) {
                            String key = entry.getKey(), pin = entry.getValue();
                            String existing = next.local.putIfAbsent(key, pin);
                            if (existing != null && !same(existing, pin)) next.alternatives.put(key, pin);
                        }
                        SuccessfulRecipeRoutes.writeJson(file, next, Data.class);
                    }
                }
            } catch (IOException | JsonParseException | IllegalStateException ex) {
                GtnhRtsMod.LOG.warn("Could not read recipe patterns for {}. Leaving files intact.", world, ex);
                // 旧收藏损坏时仍可用已经读出的本地样板，不覆盖任一文件。修复备份后可重新迁移。
                readable = false;
            }
        }
        publish(next);
    }

    private static JsonObject read(File source) throws IOException {
        if (!source.exists()) return new JsonObject();
        try (Reader in = Files.newBufferedReader(source.toPath(), StandardCharsets.UTF_8)) {
            return new JsonParser().parse(in).getAsJsonObject();
        }
    }

    private static void validate(Map<String, String> pins) throws IOException {
        if (pins == null || pins.entrySet().stream().anyMatch(e -> !valid(e.getKey(), e.getValue())))
            throw new IOException("Invalid pattern data");
    }

    private static boolean valid(String key, String pin) {
        return key != null && !key.isBlank() && pin != null && !pin.isBlank() && !"nei:unavailable_favorite".equals(pin);
    }

    private static Map<String, String> legacy(JsonObject saved) {
        Map<String, String> pins = JSON.fromJson(saved, PINS);
        Map<String, String> result = new LinkedHashMap<>();
        pins.forEach((key, pin) -> {
            if (valid(key, pin)) result.put(ItemKey.fromCanonicalKey(key).canonicalKey(), pin.trim());
        });
        return result;
    }

    // 同配方的不同选材需要保留。显示名和配方的临时序号可能在重启后改变。
    private static boolean same(String pin, String other) {
        return pin != null && other != null && PinnedRecipeSpec.sameSuccessfulRecipe(pin, other)
                && PinnedRecipeSpec.inputSignatureOf(pin).equals(PinnedRecipeSpec.inputSignatureOf(other));
    }

    boolean save(Map<String, String> batch) {
        if (data.local.entrySet().containsAll(batch.entrySet())) return true;
        Data next = new Data(data);
        batch.forEach(next::put);
        return commit(next);
    }

    boolean remove(String key, String expected) {
        if (expected == null || choices.stream().noneMatch(p -> p.key().equals(key) && p.pin().equals(expected))) return false;
        Data next = new Data(data);
        if (next.local.remove(key, expected)) {
            String alternate = next.alternatives.remove(key);
            if (alternate != null) next.local.put(key, alternate);
        } else next.alternatives.remove(key, expected);
        // 只在 RTS 删除，不反写 NEI。换收藏或取消再收藏后可以重新生成。
        if (same(expected, next.nei.get(key))) next.dismissed.put(key, next.nei.get(key));
        return commit(next);
    }

    void clearLocal() {
        if (data.local.isEmpty()) return;
        Data next = new Data(data);
        next.local.clear();
        next.alternatives.clear();
        commit(next);
    }

    boolean sync(Map<String, String> current) {
        if (data.nei.equals(current)) return true;
        Data next = new Data(data);
        next.nei.clear();
        current.forEach((key, pin) -> {
            if (valid(key, pin)) next.nei.put(key, pin);
        });
        next.dismissed.entrySet().removeIf(e -> !same(e.getValue(), next.nei.get(e.getKey())));
        return data.nei.equals(next.nei) || commit(next);
    }

    private boolean commit(Data next) {
        // 独立的试算队列没有世界文件，仅保留内存中的选择。
        if (!readable || file != null && !SuccessfulRecipeRoutes.writeJson(file, next, Data.class)) return false;
        publish(next);
        return true;
    }

    private void publish(Data next) {
        data = next;
        var selected = new LinkedHashMap<>(next.local);
        var rows = new ArrayList<ProductionQueue.Pattern>();
        next.local.forEach((key, pin) -> rows.add(new ProductionQueue.Pattern(key, pin, false, true)));
        next.alternatives.forEach((key, pin) -> rows.add(new ProductionQueue.Pattern(key, pin, false, false)));
        next.nei.forEach((key, pin) -> {
            if (same(pin, next.dismissed.get(key)) || same(pin, next.local.get(key))
                    || same(pin, next.alternatives.get(key))) return;
            boolean preferred = selected.putIfAbsent(key, pin) == null;
            rows.add(new ProductionQueue.Pattern(key, pin, true, preferred));
        });
        defaults = Collections.unmodifiableMap(selected);
        choices = List.copyOf(rows);
        changed.run();
    }
}
