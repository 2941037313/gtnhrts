package com.rtsforeman.legacy.production.recipe;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.rtsforeman.legacy.GtnhRtsMod;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 按成品记录实际做成功的路线。每个存档或服务器使用独立文件。 */
final class SuccessfulRecipeRoutes {
    private static final Gson JSON = new Gson();
    private static final Type FILE_TYPE = new TypeToken<Map<String, Map<String, String>>>() {}.getType();
    private final Map<String, Map<String, String>> routes = new LinkedHashMap<>();
    private File dataFile;

    synchronized void useWorld(File file) {
        if (Objects.equals(file, dataFile)) return;
        routes.clear();
        dataFile = file;
        pullFromDb(file);
        if (file == null || !file.isFile()) return;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            Map<String, Map<String, String>> saved = JSON.fromJson(reader, FILE_TYPE);
            if (saved == null) return;
            for (Map.Entry<String, Map<String, String>> entry : saved.entrySet()) {
                Map<String, String> route = entry.getValue();
                if (route != null && route.get(entry.getKey()) != null) {
                    routes.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(route)));
                }
            }
        } catch (IOException | JsonParseException e) {
            GtnhRtsMod.LOG.warn("Could not read successful recipe routes from {}", file, e);
        }
    }

    synchronized Map<String, String> get(ItemKey target) {
        return target == null ? Collections.emptyMap()
                : routes.getOrDefault(target.canonicalKey(), Collections.emptyMap());
    }

    synchronized void remember(ItemKey target, Map<String, String> confirmed) {
        if (target == null || confirmed == null) return;
        String key = target.canonicalKey();
        String root = confirmed.get(key);
        if (root == null || root.isEmpty()) return;
        Map<String, String> previous = get(target);
        Map<String, String> route = new LinkedHashMap<>();
        // 这一次直接用了库存里的零件时，保留上次验证过的零件做法。更换成品配方后另记一条路线。
        if (PinnedRecipeSpec.sameSuccessfulRecipe(root, previous.get(key))) route.putAll(previous);
        confirmed.forEach((item, pin) -> {
            if (pin.isEmpty()) route.remove(item);
            else route.put(item, pin);
        });
        if (route.equals(previous)) return;
        routes.put(key, Collections.unmodifiableMap(route));
        save();
    }

    synchronized void forget(ItemKey target) {
        if (target != null && routes.remove(target.canonicalKey()) != null) save();
    }

    private void save() {
        writeJson(dataFile, routes, FILE_TYPE);
    }

    static boolean writeJson(File dataFile, Object values, Type type) {
        if (dataFile == null) return false;
        Path path = dataFile.toPath().toAbsolutePath();
        Path tmp = null;
        try {
            Files.createDirectories(path.getParent());
            tmp = Files.createTempFile(path.getParent(), "routes-", ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                JSON.toJson(values, type, writer);
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                com.rtsforeman.legacy.storage.RtsDatabase db = com.rtsforeman.legacy.storage.RtsDatabase.get();
                if (db != null) {
                    try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                            "INSERT OR REPLACE INTO production_blobs (name, json, updated_at) VALUES (?,?,?)")) {
                        ps.setString(1, path.getFileName().toString());
                        ps.setString(2, JSON.toJson(values, type));
                        ps.setLong(3, System.currentTimeMillis());
                        ps.executeUpdate();
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        } catch (IOException | JsonParseException e) {
            GtnhRtsMod.LOG.warn("Could not save recipe data to {}", dataFile, e);
            return false;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    GtnhRtsMod.LOG.debug("Could not remove temporary recipe route file {}", tmp, e);
                }
            }
        }
    }

    /** SQLite（production_blobs）→ 文件：读文件前调用，库里有就以库为准覆盖本地文件。 */
    static void pullFromDb(File file) {
        try {
            com.rtsforeman.legacy.storage.RtsDatabase db = com.rtsforeman.legacy.storage.RtsDatabase.get();
            if (db == null || file == null) return;
            String json = null;
            try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT json FROM production_blobs WHERE name = ?")) {
                ps.setString(1, file.getName());
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) json = rs.getString(1);
                }
            }
            if (json == null) return;
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }
}
