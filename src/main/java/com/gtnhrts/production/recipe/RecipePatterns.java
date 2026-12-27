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

/** 每个世界一份样板库。自动规划读取每种产物最近保存的做法，样板网格保留其他手选做法。 */
final class RecipePatterns {
    private static final Gson JSON = new Gson();
    private static final Type PINS = new TypeToken<Map<String, String>>() {}.getType();
    private static final int VERSION = 3;

    // 同一次原子替换保存手选、同产物的其他做法、NEI 快照和手动删除记录。
    // 旧 .pins.json 留作备份。只有旧格式才读取它，防止删掉的样板在重进世界时复活。
    private static final class Data {
        int version = VERSION;
        Map<String, String> local = new LinkedHashMap<>();
        Map<String, List<String>> alternatives = new LinkedHashMap<>();
        Map<String, String> nei = new LinkedHashMap<>();
        Map<String, String> dismissed = new LinkedHashMap<>();

        Data() {}
        Data(Data other) {
            local.putAll(other.local);
            other.alternatives.forEach((key, pins) -> alternatives.put(key, new ArrayList<>(pins)));
            nei.putAll(other.nei);
            dismissed.putAll(other.dismissed);
        }

        void put(String key, String pin) {
            String previous = local.put(key, pin);
            var others = alternatives.get(key);
            if (others == null) return;
            if (others.removeIf(candidate -> same(pin, candidate)) && previous != null && !same(pin, previous)) {
                others.add(0, previous);
            }
            if (others.isEmpty()) alternatives.remove(key);
        }

        // 网格只编辑点中的那一格。新建或另存收藏时，保留原先可以自动调用的本地样板。
        void edit(String key, String pin, String replaced) {
            String previous = local.put(key, pin);
            var others = alternatives.computeIfAbsent(key, unused -> new ArrayList<>());
            others.removeIf(candidate -> candidate.equals(replaced) || same(pin, candidate));
            if (previous != null && !previous.equals(replaced) && !same(pin, previous)) others.add(0, previous);
            if (others.isEmpty()) alternatives.remove(key);
        }

        boolean hasOther(String key, String pin) {
            return alternatives.getOrDefault(key, List.of()).stream().anyMatch(other -> same(pin, other));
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
    Map<String, String> nei() { return Collections.unmodifiableMap(data.nei); }
    File file() { return file; }

    /** 在独立副本校验完整文件，失败时保留本次游戏已载入的样板并阻止覆盖损坏的文件。 */
    boolean reload(File world) {
        if (file == null || world == null || (!file.exists() && !choices.isEmpty())) return false;
        var candidate = new RecipePatterns(() -> {});
        candidate.load(world);
        if (!file.equals(candidate.file)) return false;
        readable = candidate.readable;
        if (readable) publish(candidate.data);
        return readable;
    }

    void load(File world) {
        file = world == null ? null : new File(world.getParentFile(), world.getName() + ".patterns.json");
        readable = true;
        Data next = new Data();
        if (file != null) {
            try {
                JsonObject saved = read(file);
                if (saved.has("version")) {
                    var version = saved.get("version");
                    if (!version.isJsonPrimitive()) throw new IOException("Invalid pattern version");
                    if ("2".equals(version.getAsString())) {
                        // v2 每个产物至多有一张迁移来的备选样板。等实际写入时再升级文件。
                        Map<String, String> old = saved.has("alternatives")
                                ? JSON.fromJson(saved.get("alternatives"), PINS) : Map.of();
                        validate(old);
                        var migrated = new LinkedHashMap<String, List<String>>();
                        old.forEach((key, pin) -> migrated.put(key, List.of(pin)));
                        saved.add("alternatives", JSON.toJsonTree(migrated));
                        saved.addProperty("version", VERSION);
                    } else if (!Integer.toString(VERSION).equals(version.getAsString())) {
                        throw new IOException("Unsupported pattern version " + version);
                    }
                    Data stored = JSON.fromJson(saved, Data.class);
                    validate(stored.local);
                    if (stored.alternatives == null) throw new IOException("Invalid pattern alternatives");
                    for (var e : stored.alternatives.entrySet()) {
                        if (!stored.local.containsKey(e.getKey()) || e.getValue() == null || e.getValue().isEmpty()
                                || e.getValue().stream().anyMatch(pin -> !valid(e.getKey(), pin)))
                            throw new IOException("Invalid pattern alternatives");
                    }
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
                            if (existing != null && !same(existing, pin)) next.alternatives.put(key, List.of(pin));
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
        return pin != null && other != null && PinnedRecipeSpec.sameSavedChoice(pin, other)
                && PinnedRecipeSpec.inputSignatureOf(pin).equals(PinnedRecipeSpec.inputSignatureOf(other));
    }

    boolean save(Map<String, String> batch) {
        if (data.local.entrySet().containsAll(batch.entrySet())) return true;
        Data next = new Data(data);
        batch.forEach(next::put);
        return commit(next);
    }

    boolean edit(String key, String pin, ProductionQueue.Pattern expected) {
        if (!readable || expected != null && (!expected.key().equals(key) || !choices.contains(expected))) return false;
        var next = new Data(data);
        next.edit(key, pin, expected == null || expected.fromNei() ? null : expected.pin());
        return next.local.equals(data.local) && next.alternatives.equals(data.alternatives) || commit(next);
    }

    boolean remove(String key, String expected) {
        if (expected == null || choices.stream().noneMatch(p -> p.key().equals(key) && p.pin().equals(expected))) return false;
        Data next = new Data(data);
        var others = next.alternatives.get(key);
        if (next.local.remove(key, expected)) {
            if (others != null) next.local.put(key, others.remove(0));
        } else if (others != null) others.remove(expected);
        if (others != null && others.isEmpty()) next.alternatives.remove(key);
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
        next.alternatives.forEach((key, pins) -> pins.forEach(pin ->
                rows.add(new ProductionQueue.Pattern(key, pin, false, false))));
        next.nei.forEach((key, pin) -> {
            if (same(pin, next.dismissed.get(key)) || same(pin, next.local.get(key))
                    || next.hasOther(key, pin)) return;
            boolean preferred = selected.putIfAbsent(key, pin) == null;
            rows.add(new ProductionQueue.Pattern(key, pin, true, preferred));
        });
        defaults = Collections.unmodifiableMap(selected);
        choices = List.copyOf(rows);
        changed.run();
    }
}
