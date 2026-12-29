package com.rtsforeman.legacy.building.maintenance;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.storage.RtsDatabase;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageCacheStore;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * S5 维护监视持久化：按 world + dim 保存到 {@code config/gtnhrts/maintenance/<worldKey>_d<dim>.json}。
 *
 * <p>与 {@code BuildOrderStore} 同款：手写 JSON（不依赖反射/Gson 字段绑定）、单条损坏只跳过该条、
 * 文件整体损坏返回空列表并记日志、写 .tmp → 原子替换、世界键清洗防路径逃逸、旧档缺字段用默认值
 * （缺 state 默认 UNKNOWN 而不是 HEALTHY）。独立于 BuildOrderStore 文件。</p>
 */
public final class StationWatchStore {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_WATCHES_PER_FILE = 200;
    public static final int MAX_HISTORY_PER_WATCH = StationWatch.HISTORY_LIMIT;

    private static final StationWatchStore INSTANCE = new StationWatchStore(null);

    /** null = 运行时按 Minecraft.mcDataDir 解析；非 null 为测试/隔离目录。 */
    private final File explicitDir;
    /** 隔离目录模式（测试）下自己打开的小库；null = 用统一 RtsDatabase.get()。 */
    private RtsDatabase isolatedDb;

    public StationWatchStore(File explicitDir) {
        this.explicitDir = explicitDir;
    }

    public static StationWatchStore get() {
        return INSTANCE;
    }

    /** 创建绑定到指定目录的独立 store（单测用；不触碰全局单例与 Minecraft 运行时）。 */
    public static StationWatchStore forDirectory(File dir) {
        return new StationWatchStore(dir);
    }

    /** 当前客户端世界的持久化键（与 WorkArea / 仓储缓存一致，如 {@code sp_World}）。 */
    public static String currentWorldKey(Minecraft mc) {
        try {
            return StorageCacheStore.resolveCurrentWorldKey(mc);
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public File resolveDirectory() {
        if (explicitDir != null) return explicitDir;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            File dataDir = mc != null && mc.mcDataDir != null ? mc.mcDataDir : new File(".");
            return new File(new File(dataDir, "config/gtnhrts"), "maintenance");
        } catch (Throwable ignored) {
            return new File("config/gtnhrts/maintenance");
        }
    }

    /** 解析某 world/dim 的监视文件；文件名中的世界键会清洗掉路径分隔符等非法字符。 */
    public File resolveFile(String worldKey, int dim) {
        return new File(resolveDirectory(), safeToken(worldKey) + "_d" + dim + ".json");
    }

    static String safeToken(String raw) {
        if (raw == null) return "unknown";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "unknown";
        String safe = trimmed.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) return "unknown";
        return safe;
    }

    /** 读取某 world/dim 的监视目标；缺失/损坏/格式不符时返回空列表（或跳过坏条目），绝不抛出。 */
    public List<StationWatch> load(String worldKey, int dim) {
        String key = worldKey == null ? "" : worldKey;
        RtsDatabase db = db();
        if (db != null) {
            try {
                List<StationWatch> fromDb = loadDb(db, key, dim);
                if (!fromDb.isEmpty()) return fromDb;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Maintenance] SQLite load failed: {}", t.toString());
            }
        }
        List<StationWatch> legacy = loadLegacyFile(key, dim);
        if (db != null && !legacy.isEmpty()) {
            try {
                saveDb(db, key, dim, legacy);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Maintenance] legacy import -> SQLite failed: {}", t.toString());
            }
        }
        return legacy;
    }

    /** 旧 JSON 文件读取（旧存档 / 首次导入 fallback）。 */
    private List<StationWatch> loadLegacyFile(String key, int dim) {
        List<StationWatch> out = new ArrayList<>();
        File file = resolveFile(key, dim);
        if (file == null || !file.isFile()) return out;
        try {
            byte[] raw = Files.readAllBytes(file.toPath());
            String text = new String(raw, StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return out;
            JsonElement root = new JsonParser().parse(text);
            if (root == null || !root.isJsonObject()) {
                GtnhRtsMod.LOG.warn("[Maintenance] Ignoring watch file with invalid root: {}", file);
                return out;
            }
            JsonElement watchesEl = root.getAsJsonObject().get("watches");
            if (watchesEl == null || !watchesEl.isJsonArray()) {
                GtnhRtsMod.LOG.warn("[Maintenance] Watch file has no watches array: {}", file);
                return out;
            }
            Set<String> seen = new HashSet<>();
            for (JsonElement el : watchesEl.getAsJsonArray()) {
                try {
                    StationWatch watch = parseWatch(el, key, dim);
                    if (watch != null && seen.add(watch.id) && out.size() < MAX_WATCHES_PER_FILE) {
                        out.add(watch);
                    }
                } catch (RuntimeException bad) {
                    GtnhRtsMod.LOG.warn("[Maintenance] Skipping malformed watch in {}: {}",
                            file.getName(), bad.toString());
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Maintenance] Failed to read watches {}: {}", file, t.toString());
            return new ArrayList<>();
        }
        return out;
    }

    /** 原子写入某 world/dim 的监视列表；返回是否成功。 */
    public boolean save(String worldKey, int dim, List<StationWatch> watches) {
        String key = worldKey == null ? "" : worldKey;
        boolean dbOk = false;
        RtsDatabase db = db();
        if (db != null) {
            try {
                saveDb(db, key, dim, watches);
                dbOk = true;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Maintenance] SQLite save failed: {}", t.toString());
            }
        }
        boolean fileOk = saveLegacyFile(key, dim, watches);
        return dbOk || fileOk;
    }

    /** 兼容快照：仍写一份老 JSON（旧版本 / 测试读取用），SQLite 是权威。 */
    private boolean saveLegacyFile(String key, int dim, List<StationWatch> watches) {
        File file = resolveFile(key, dim);
        if (file == null) return false;
        String json;
        try {
            json = serialize(key, dim, watches);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Maintenance] Failed to serialize watches: {}", t.toString());
            return false;
        }
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            GtnhRtsMod.LOG.warn("[Maintenance] Cannot create watch directory {}", dir);
            return false;
        }
        File tmp = new File(dir, file.getName() + ".tmp");
        try {
            Files.write(tmp.toPath(), json.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Maintenance] Failed to save watches {}: {}", file, t.toString());
            try {
                Files.deleteIfExists(tmp.toPath());
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    public String serialize(String worldKey, int dim, List<StationWatch> watches) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA_VERSION);
        root.addProperty("worldKey", worldKey == null ? "" : worldKey);
        root.addProperty("dim", dim);
        root.addProperty("savedAt", System.currentTimeMillis());
        JsonArray arr = new JsonArray();
        if (watches != null) {
            for (StationWatch watch : watches) {
                if (watch == null || watch.id == null || watch.id.trim().isEmpty() || watch.controllerPos == null) {
                    continue;
                }
                if (arr.size() >= MAX_WATCHES_PER_FILE) break;
                arr.add(toJson(watch));
            }
        }
        root.add("watches", arr);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    // ------------------------------------------------------------------
    //  StationWatch → JSON
    // ------------------------------------------------------------------

    private static JsonArray triple(int a, int b, int c) {
        JsonArray arr = new JsonArray();
        arr.add(new com.google.gson.JsonPrimitive(a));
        arr.add(new com.google.gson.JsonPrimitive(b));
        arr.add(new com.google.gson.JsonPrimitive(c));
        return arr;
    }

    private static JsonObject toJson(StationWatch w) {
        JsonObject o = new JsonObject();
        o.addProperty("id", w.id);
        o.addProperty("worldKey", w.worldKey == null ? "" : w.worldKey);
        o.addProperty("dimensionId", w.dimensionId);
        o.add("pos", triple(w.controllerPos.x, w.controllerPos.y, w.controllerPos.z));
        o.addProperty("stationType", w.stationType == null ? "" : w.stationType);
        o.addProperty("machineId", w.machineId == null ? "" : w.machineId);
        o.addProperty("displayName", w.displayName == null ? "" : w.displayName);
        o.addProperty("metaTileId", w.metaTileId);
        o.addProperty("tier", w.tier);
        o.addProperty("source", (w.source == null ? WatchSource.MANUAL : w.source).name());
        o.addProperty("sourceRef", w.sourceRef == null ? "" : w.sourceRef);
        o.addProperty("enabled", w.enabled);
        o.addProperty("autoMaintenance", w.autoMaintenance);
        o.addProperty("autoRebuild", w.autoRebuild);
        o.addProperty("createdAt", w.createdAt);
        o.addProperty("lastCheckedAt", w.lastCheckedAt);
        o.addProperty("nextCheckAt", w.nextCheckAt);
        o.addProperty("stateSince", w.stateSince);
        o.addProperty("state", (w.state == null ? WatchState.UNKNOWN : w.state).name());
        o.addProperty("lastHealth", (w.lastHealth == null ? WatchState.UNKNOWN : w.lastHealth).name());
        o.addProperty("lastIssueCode", w.lastIssueCode == null ? "" : w.lastIssueCode);
        o.addProperty("detail", w.detail == null ? "" : w.detail);
        o.addProperty("consecutiveFailures", w.consecutiveFailures);
        o.addProperty("cooldownUntil", w.cooldownUntil);
        o.addProperty("abandoned", w.abandoned);
        o.addProperty("lastAttemptAt", w.lastAttemptAt);
        o.addProperty("repairAttempts", w.repairAttempts);
        o.addProperty("lastAlertAt", w.lastAlertAt);
        o.addProperty("lastAlertedCode", w.lastAlertedCode == null ? "" : w.lastAlertedCode);

        JsonArray hist = new JsonArray();
        int size = w.history.size();
        int from = Math.max(0, size - MAX_HISTORY_PER_WATCH);
        for (int i = from; i < size; i++) {
            MaintenanceRecord rec = w.history.get(i);
            if (rec == null) continue;
            JsonObject r = new JsonObject();
            r.addProperty("time", rec.time);
            r.addProperty("issueCode", rec.issueCode);
            r.addProperty("action", rec.action);
            r.addProperty("outcome", rec.outcome);
            r.addProperty("detail", rec.detail);
            hist.add(r);
        }
        o.add("history", hist);
        return o;
    }

    // ------------------------------------------------------------------
    //  JSON → StationWatch
    // ------------------------------------------------------------------

    private static StationWatch parseWatch(JsonElement el, String worldKey, int dim) {
        if (el == null || !el.isJsonObject()) throw new IllegalArgumentException("watch is not an object");
        JsonObject o = el.getAsJsonObject();
        String id = str(o, "id", "");
        if (id.trim().isEmpty()) throw new IllegalArgumentException("missing id");
        int[] pos = triple(o, "pos");
        if (pos == null) throw new IllegalArgumentException("missing controller position");

        StationWatch w = new StationWatch();
        w.id = id;
        w.worldKey = worldKey == null ? "" : worldKey;
        w.dimensionId = dim;
        w.controllerPos = new BlockPos3(pos[0], pos[1], pos[2]);
        w.stationType = str(o, "stationType", "");
        w.machineId = str(o, "machineId", "");
        w.displayName = str(o, "displayName", "");
        w.metaTileId = intVal(o, "metaTileId", -1);
        w.tier = intVal(o, "tier", -1);
        w.source = WatchSource.parse(str(o, "source", null), WatchSource.MANUAL);
        w.sourceRef = str(o, "sourceRef", "");
        w.enabled = boolVal(o, "enabled", true);
        w.autoMaintenance = boolVal(o, "autoMaintenance", true);
        w.autoRebuild = boolVal(o, "autoRebuild", false);
        w.createdAt = longVal(o, "createdAt", 0L);
        w.lastCheckedAt = longVal(o, "lastCheckedAt", 0L);
        w.nextCheckAt = longVal(o, "nextCheckAt", 0L);
        w.stateSince = longVal(o, "stateSince", 0L);
        w.state = WatchState.parse(str(o, "state", null), WatchState.UNKNOWN);
        w.lastHealth = WatchState.parse(str(o, "lastHealth", null), WatchState.UNKNOWN);
        if (!w.enabled) w.state = WatchState.PAUSED;
        w.lastIssueCode = str(o, "lastIssueCode", "");
        w.detail = str(o, "detail", "");
        w.consecutiveFailures = Math.max(0, intVal(o, "consecutiveFailures", 0));
        w.cooldownUntil = longVal(o, "cooldownUntil", 0L);
        w.abandoned = boolVal(o, "abandoned", false);
        w.lastAttemptAt = longVal(o, "lastAttemptAt", 0L);
        w.repairAttempts = Math.max(0, intVal(o, "repairAttempts", 0));
        w.lastAlertAt = longVal(o, "lastAlertAt", 0L);
        w.lastAlertedCode = str(o, "lastAlertedCode", "");

        JsonElement histEl = o.get("history");
        if (histEl != null && histEl.isJsonArray()) {
            JsonArray arr = histEl.getAsJsonArray();
            int from = Math.max(0, arr.size() - MAX_HISTORY_PER_WATCH);
            for (int i = from; i < arr.size(); i++) {
                JsonElement re = arr.get(i);
                if (re == null || !re.isJsonObject()) continue;
                JsonObject r = re.getAsJsonObject();
                if (!r.has("time") && !r.has("issueCode")) continue; // 空 / 不完整的历史条跳过
                w.history.add(new MaintenanceRecord(longVal(r, "time", 0L),
                        str(r, "issueCode", ""), str(r, "action", ""),
                        str(r, "outcome", ""), str(r, "detail", "")));
            }
        }
        return w;
    }

    private static String str(JsonObject o, String key, String def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsString();
        } catch (RuntimeException ignored) {
            return def;
        }
    }

    private static int intVal(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsInt();
        } catch (RuntimeException ignored) {
            return def;
        }
    }

    private static long longVal(JsonObject o, String key, long def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsLong();
        } catch (RuntimeException ignored) {
            return def;
        }
    }

    private static boolean boolVal(JsonObject o, String key, boolean def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsBoolean();
        } catch (RuntimeException ignored) {
            return def;
        }
    }

    private static int[] triple(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonArray()) return null;
        JsonArray arr = e.getAsJsonArray();
        if (arr.size() < 3) return null;
        try {
            return new int[]{arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt()};
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ SQLite (station_watches)

    private RtsDatabase db() {
        if (explicitDir == null) return RtsDatabase.get();
        if (isolatedDb == null) {
            try {
                isolatedDb = RtsDatabase.open(new File(explicitDir, "gtnhrts.db"));
            } catch (Throwable t) {
                return null;
            }
        }
        return isolatedDb;
    }

    private static List<StationWatch> loadDb(RtsDatabase db, String key, int dim) throws Exception {
        List<StationWatch> out = new ArrayList<>();
        try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                "SELECT id, json FROM station_watches WHERE world_key = ? AND dim = ? ORDER BY seq ASC")) {
            ps.setString(1, key);
            ps.setInt(2, dim);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                Set<String> seen = new HashSet<>();
                while (rs.next()) {
                    try {
                        JsonElement el = new JsonParser().parse(rs.getString(2));
                        StationWatch w = parseWatch(el, key, dim);
                        if (w != null && seen.add(w.id) && out.size() < MAX_WATCHES_PER_FILE) out.add(w);
                    } catch (RuntimeException bad) {
                        GtnhRtsMod.LOG.warn("[Maintenance] Skipping malformed watch row {}: {}", rs.getString(1), bad.toString());
                    }
                }
            }
        }
        return out;
    }

    private static void saveDb(RtsDatabase db, String key, int dim, List<StationWatch> watches) throws Exception {
        db.tx(c -> {
            try (java.sql.PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM station_watches WHERE world_key = ? AND dim = ?")) {
                ps.setString(1, key);
                ps.setInt(2, dim);
                ps.executeUpdate();
            }
            if (watches != null && !watches.isEmpty()) {
                long now = System.currentTimeMillis();
                try (java.sql.PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO station_watches (id, world_key, dim, seq, json, updated_at) VALUES (?,?,?,?,?,?)")) {
                    int seq = 0;
                    for (StationWatch w : watches) {
                        if (w == null || w.id == null) continue;
                        ps.setString(1, w.id);
                        ps.setString(2, key);
                        ps.setInt(3, dim);
                        ps.setInt(4, seq++);
                        ps.setString(5, toJson(w).toString());
                        ps.setLong(6, now);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            return null;
        });
    }
}
