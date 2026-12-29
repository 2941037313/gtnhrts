package com.rtsforeman.legacy.building.construction;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.storage.RtsDatabase;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageCacheStore;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.util.ForgeDirection;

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
 * 建设订单持久化：按 world + dim 保存到 {@code config/gtnhrts/build/<worldKey>_d<dim>.json}。
 *
 * <p>JSON 手写读写（不依赖反射/Gson 字段绑定）；单条损坏只跳过该条，文件整体损坏返回空列表并记日志，
 * 不会让游戏崩溃。保存采用「写 .tmp → 原子替换」，避免半截文件。</p>
 */
public final class BuildOrderStore {
    public static final int SCHEMA_VERSION = 1;
    private static final int MAX_ORDERS_PER_FILE = 200;
    private static final BuildOrderStore INSTANCE = new BuildOrderStore(null);

    /** null = 运行时按 Minecraft.mcDataDir 解析；非 null 为测试/隔离目录。 */
    private final File explicitDir;
    /** 隔离目录模式（测试）下自己打开的小库；null = 用统一 RtsDatabase.get()。 */
    private RtsDatabase isolatedDb;

    public BuildOrderStore(File explicitDir) {
        this.explicitDir = explicitDir;
    }

    public static BuildOrderStore get() {
        return INSTANCE;
    }

    /** 创建绑定到指定目录的独立 store（单测用；不触碰全局单例与 Minecraft 运行时）。 */
    public static BuildOrderStore forDirectory(File dir) {
        return new BuildOrderStore(dir);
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
            return new File(new File(dataDir, "config/gtnhrts"), "build");
        } catch (Throwable ignored) {
            return new File("config/gtnhrts/build");
        }
    }

    /** 解析某 world/dim 的订单文件；文件名中的世界键会清洗掉路径分隔符等非法字符。 */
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

    /** 读取某 world/dim 的订单；缺失/损坏/格式不符时返回空列表（或跳过坏条目），绝不抛出。 */
    public List<BuildOrder> load(String worldKey, int dim) {
        String key = worldKey == null ? "" : worldKey;
        RtsDatabase db = db();
        if (db != null) {
            try {
                List<BuildOrder> fromDb = loadDb(db, key, dim);
                if (!fromDb.isEmpty()) return fromDb;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Build] SQLite load failed: {}", t.toString());
            }
        }
        List<BuildOrder> legacy = loadLegacyFile(key, dim);
        if (db != null && !legacy.isEmpty()) {
            try {
                saveDb(db, key, dim, legacy);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Build] legacy import -> SQLite failed: {}", t.toString());
            }
        }
        return legacy;
    }

    /** 旧 JSON 文件读取（旧存档 / 首次导入的 fallback）。 */
    private List<BuildOrder> loadLegacyFile(String key, int dim) {
        List<BuildOrder> out = new ArrayList<>();
        File file = resolveFile(key, dim);
        if (file == null || !file.isFile()) return out;
        try {
            byte[] raw = Files.readAllBytes(file.toPath());
            String text = new String(raw, StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return out;
            JsonElement root = new JsonParser().parse(text);
            if (root == null || !root.isJsonObject()) {
                GtnhRtsMod.LOG.warn("[Build] Ignoring build order file with invalid root: {}", file);
                return out;
            }
            JsonElement ordersEl = root.getAsJsonObject().get("orders");
            if (ordersEl == null || !ordersEl.isJsonArray()) {
                GtnhRtsMod.LOG.warn("[Build] Build order file has no orders array: {}", file);
                return out;
            }
            Set<String> seen = new HashSet<>();
            for (JsonElement el : ordersEl.getAsJsonArray()) {
                try {
                    BuildOrder order = parseOrder(el, key, dim);
                    if (order != null && seen.add(order.id) && out.size() < MAX_ORDERS_PER_FILE) {
                        out.add(order);
                    }
                } catch (RuntimeException bad) {
                    GtnhRtsMod.LOG.warn("[Build] Skipping malformed build order in {}: {}",
                            file.getName(), bad.toString());
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] Failed to read build orders {}: {}", file, t.toString());
            return new ArrayList<>();
        }
        return out;
    }

    /** 原子写入某 world/dim 的订单列表；返回是否成功。 */
    public boolean save(String worldKey, int dim, List<BuildOrder> orders) {
        String key = worldKey == null ? "" : worldKey;
        boolean dbOk = false;
        RtsDatabase db = db();
        if (db != null) {
            try {
                saveDb(db, key, dim, orders);
                dbOk = true;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Build] SQLite save failed: {}", t.toString());
            }
        }
        boolean fileOk = saveLegacyFile(key, dim, orders);
        return dbOk || fileOk;
    }

    /** 兼容快照：仍写一份老 JSON（旧版本 / 测试读取用），SQLite 是权威。 */
    private boolean saveLegacyFile(String key, int dim, List<BuildOrder> orders) {
        File file = resolveFile(key, dim);
        if (file == null) return false;
        String json;
        try {
            json = serialize(key, dim, orders);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] Failed to serialize build orders: {}", t.toString());
            return false;
        }
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            GtnhRtsMod.LOG.warn("[Build] Cannot create build order directory {}", dir);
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
            GtnhRtsMod.LOG.warn("[Build] Failed to save build orders {}: {}", file, t.toString());
            try {
                Files.deleteIfExists(tmp.toPath());
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    public String serialize(String worldKey, int dim, List<BuildOrder> orders) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA_VERSION);
        root.addProperty("worldKey", worldKey == null ? "" : worldKey);
        root.addProperty("dim", dim);
        root.addProperty("savedAt", System.currentTimeMillis());
        JsonArray arr = new JsonArray();
        if (orders != null) {
            for (BuildOrder order : orders) {
                if (order != null) arr.add(toJson(order));
            }
        }
        root.add("orders", arr);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    // ------------------------------------------------------------------
    //  BuildOrder → JSON
    // ------------------------------------------------------------------

    private static JsonArray triple(int a, int b, int c) {
        JsonArray arr = new JsonArray();
        arr.add(new com.google.gson.JsonPrimitive(a));
        arr.add(new com.google.gson.JsonPrimitive(b));
        arr.add(new com.google.gson.JsonPrimitive(c));
        return arr;
    }

    private static JsonObject toJson(BuildOrder order) {
        JsonObject o = new JsonObject();
        o.addProperty("id", order.id);
        o.addProperty("createdAt", order.createdAt);
        o.addProperty("worldId", order.worldId);
        o.addProperty("dim", order.dim);
        o.addProperty("areaLabel", order.areaLabel);
        o.add("min", triple(order.box.minX, order.box.minY, order.box.minZ));
        o.add("max", triple(order.box.maxX, order.box.maxY, order.box.maxZ));
        o.addProperty("deviceId", order.deviceId);
        o.addProperty("count", order.count);
        o.addProperty("layout", order.layout == null ? BatchSitePlanner.Layout.AUTO.name() : order.layout.name());
        if (order.targetY == BuildOrder.NO_TARGET_Y) o.add("targetY", JsonNull.INSTANCE);
        else o.addProperty("targetY", order.targetY);
        o.addProperty("fillItem", order.fillItem);
        o.addProperty("kind", order.kind.name());
        if (order.isRoof()) o.addProperty("roofY", order.roofY);
        else o.add("roofY", JsonNull.INSTANCE);
        o.addProperty("roofItem", order.roofItem);
        // S3：多方块字段（全部可选；老存档缺省 = 非多方块订单）
        o.addProperty("structure", order.structure);
        o.addProperty("structureId", order.structureId == null ? "" : order.structureId);
        o.addProperty("requiredTier", order.requiredTier);
        o.addProperty("structureMode", order.structureMode == null
                ? BuildOrder.STRUCTURE_MODE_AUTO : order.structureMode);
        o.addProperty("structureFacing", order.structureFacing == null ? "" : order.structureFacing);

        o.addProperty("stage", order.getStage().name());
        o.addProperty("state", order.getState().name());
        o.addProperty("attempts", order.getAttempts());
        BuildOrder.Site site = order.getSite();
        if (site == null) {
            o.add("site", JsonNull.INSTANCE);
        } else {
            JsonObject s = new JsonObject();
            s.add("pos", triple(site.pos.x, site.pos.y, site.pos.z));
            s.addProperty("facing", site.facing.name());
            o.add("site", s);
        }
        BlockPos3 station = order.getStationPos();
        if (station == null) o.add("stationPos", JsonNull.INSTANCE);
        else o.add("stationPos", triple(station.x, station.y, station.z));
        o.addProperty("lastError", order.getLastError());
        o.addProperty("detail", order.getDetail());
        if (order.getResolvedY() == BuildOrder.NO_TARGET_Y) o.add("resolvedY", JsonNull.INSTANCE);
        else o.addProperty("resolvedY", order.getResolvedY());
        o.addProperty("planCut", order.getPlanCut());
        o.addProperty("planFill", order.getPlanFill());
        o.addProperty("planSkip", order.getPlanSkip());
        o.addProperty("progressDone", order.getProgressDone());
        o.addProperty("progressTotal", order.getProgressTotal());
        JsonArray pendingSites = new JsonArray();
        for (BuildOrder.Site pending : order.getPendingSites()) {
            if (pending == null) continue;
            JsonObject ps = new JsonObject();
            ps.add("pos", triple(pending.pos.x, pending.pos.y, pending.pos.z));
            ps.addProperty("facing", pending.facing.name());
            pendingSites.add(ps);
        }
        o.add("pendingSites", pendingSites);
        o.addProperty("sitesBuilt", order.getSitesBuilt());
        // S4 P3：供电集成字段（全部可选；老存档缺省 = 未进入供电）
        o.addProperty("skipPower", order.isSkipPower());
        if (order.getPowerTicketId() == null) o.add("powerTicketId", JsonNull.INSTANCE);
        else o.addProperty("powerTicketId", order.getPowerTicketId());
        o.addProperty("powerTicketState", order.getPowerTicketState() == null ? "" : order.getPowerTicketState());
        o.addProperty("powerWarning", order.getPowerWarning() == null ? "" : order.getPowerWarning());
        JsonArray builtSites = new JsonArray();
        for (BuildOrder.Site built : order.getBuiltSites()) {
            if (built == null) continue;
            JsonObject bs = new JsonObject();
            bs.add("pos", triple(built.pos.x, built.pos.y, built.pos.z));
            bs.addProperty("facing", built.facing.name());
            builtSites.add(bs);
        }
        o.add("builtSites", builtSites);
        o.addProperty("updatedAt", order.getUpdatedAt());
        return o;
    }

    // ------------------------------------------------------------------
    //  JSON → BuildOrder
    // ------------------------------------------------------------------

    private static BuildOrder parseOrder(JsonElement el, String worldKey, int dim) {
        if (el == null || !el.isJsonObject()) throw new IllegalArgumentException("order is not an object");
        JsonObject o = el.getAsJsonObject();
        String id = str(o, "id", "");
        if (id.trim().isEmpty()) throw new IllegalArgumentException("missing id");
        int[] min = triple(o, "min");
        int[] max = triple(o, "max");
        if (min == null || max == null) throw new IllegalArgumentException("missing area bounds");
        AreaBox box = new AreaBox(min[0], min[1], min[2], max[0], max[1], max[2]);
        long createdAt = longVal(o, "createdAt", 0L);
        String areaLabel = str(o, "areaLabel", "");
        String deviceId = str(o, "deviceId", "");
        int count = intVal(o, "count", deviceId.isEmpty() ? 0 : 1);
        int targetY = BuildOrder.NO_TARGET_Y;
        JsonElement ty = o.get("targetY");
        if (ty != null && !ty.isJsonNull()) {
            try {
                targetY = ty.getAsInt();
            } catch (RuntimeException ignored) {
                targetY = BuildOrder.NO_TARGET_Y;
            }
        }
        String fillItem = str(o, "fillItem", "");
        BatchSitePlanner.Layout layout = BatchSitePlanner.Layout.parse(str(o, "layout", null));

        // S2：kind 缺失（S0/S1 老存档）时按 deviceId 是否为空推断 BUILD/FLATTEN。
        BuildOrder.Kind kind = BuildOrder.parseKind(str(o, "kind", null));
        int roofY = BuildOrder.NO_ROOF_Y;
        JsonElement roofYEl = o.get("roofY");
        if (roofYEl != null && !roofYEl.isJsonNull()) {
            try {
                roofY = roofYEl.getAsInt();
            } catch (RuntimeException ignored) {
                roofY = BuildOrder.NO_ROOF_Y;
            }
        }
        String roofItem = str(o, "roofItem", "");
        boolean structure = boolVal(o, "structure", false);
        String structureId = str(o, "structureId", "");
        int requiredTier = Math.max(0, intVal(o, "requiredTier", 0));
        String structureMode = str(o, "structureMode", BuildOrder.STRUCTURE_MODE_AUTO);
        String structureFacing = str(o, "structureFacing", "");

        BuildOrder order = new BuildOrder(id, createdAt, worldKey, dim, areaLabel, box,
                deviceId, count, targetY, fillItem, layout, kind, roofY, roofItem,
                structure, structureId, requiredTier, structureMode, structureFacing);

        BuildOrder.Stage stage = parseStage(str(o, "stage", BuildOrder.Stage.FLATTEN.name()));
        BuildOrder.State state = parseState(str(o, "state", BuildOrder.State.QUEUED.name()));
        int attempts = Math.max(0, intVal(o, "attempts", 0));

        BuildOrder.Site site = parseSite(o.get("site"));
        BlockPos3 stationPos = null;
        int[] station = triple(o, "stationPos");
        if (station != null) stationPos = new BlockPos3(station[0], station[1], station[2]);

        String lastError = str(o, "lastError", "");
        String detail = str(o, "detail", "");

        int resolvedY = BuildOrder.NO_TARGET_Y;
        JsonElement ry = o.get("resolvedY");
        if (ry != null && !ry.isJsonNull()) {
            try {
                resolvedY = ry.getAsInt();
            } catch (RuntimeException ignored) {
                resolvedY = BuildOrder.NO_TARGET_Y;
            }
        }
        int planCut = Math.max(0, intVal(o, "planCut", 0));
        int planFill = Math.max(0, intVal(o, "planFill", 0));
        int planSkip = Math.max(0, intVal(o, "planSkip", 0));
        int progressDone = Math.max(0, intVal(o, "progressDone", 0));
        int progressTotal = Math.max(0, intVal(o, "progressTotal", 0));
        long updatedAt = longVal(o, "updatedAt", 0L);

        order.restoreState(stage, state, attempts, site, stationPos, lastError, detail, resolvedY,
                planCut, planFill, planSkip, progressDone, progressTotal, updatedAt);
        List<BuildOrder.Site> pendingSites = new ArrayList<>();
        JsonElement pendingEl = o.get("pendingSites");
        if (pendingEl != null && pendingEl.isJsonArray()) {
            for (JsonElement pe : pendingEl.getAsJsonArray()) {
                BuildOrder.Site parsed = parseSite(pe);
                if (parsed != null) pendingSites.add(parsed);
            }
        }
        order.restoreBatch(pendingSites, Math.max(0, intVal(o, "sitesBuilt", 0)));

        // S4 P3：供电字段。老存档没有 builtSites → 退化为仅有 stationPos（若存在）。
        List<BuildOrder.Site> builtSites = new ArrayList<>();
        JsonElement builtEl = o.get("builtSites");
        if (builtEl != null && builtEl.isJsonArray()) {
            for (JsonElement be : builtEl.getAsJsonArray()) {
                BuildOrder.Site parsed = parseSite(be);
                if (parsed != null) builtSites.add(parsed);
            }
        } else if (stationPos != null) {
            ForgeDirection builtFacing = site != null && stationPos.equals(site.pos)
                    ? site.facing : ForgeDirection.UNKNOWN;
            builtSites.add(new BuildOrder.Site(stationPos, builtFacing));
        }
        JsonElement ticketEl = o.get("powerTicketId");
        String powerTicketId = ticketEl != null && ticketEl.isJsonPrimitive() ? str(o, "powerTicketId", null) : null;
        order.restorePower(powerTicketId, builtSites, boolVal(o, "skipPower", false),
                str(o, "powerTicketState", ""), str(o, "powerWarning", ""));
        return order;
    }

    private static BuildOrder.Site parseSite(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject so = el.getAsJsonObject();
        int[] pos = triple(so, "pos");
        if (pos == null) return null;
        ForgeDirection facing = parseFacing(str(so, "facing", null));
        return new BuildOrder.Site(new BlockPos3(pos[0], pos[1], pos[2]), facing);
    }

    private static BuildOrder.Stage parseStage(String raw) {
        if (raw != null) {
            try {
                return BuildOrder.Stage.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return BuildOrder.Stage.FLATTEN;
    }

    private static BuildOrder.State parseState(String raw) {
        if (raw != null) {
            try {
                return BuildOrder.State.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return BuildOrder.State.QUEUED;
    }

    private static ForgeDirection parseFacing(String raw) {
        if (raw != null) {
            try {
                return ForgeDirection.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return ForgeDirection.UNKNOWN;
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

    // ------------------------------------------------------------------ SQLite (build_orders)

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

    private static List<BuildOrder> loadDb(RtsDatabase db, String key, int dim) throws Exception {
        List<BuildOrder> out = new ArrayList<>();
        try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                "SELECT id, json FROM build_orders WHERE world_key = ? AND dim = ? ORDER BY seq ASC")) {
            ps.setString(1, key);
            ps.setInt(2, dim);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                Set<String> seen = new HashSet<>();
                while (rs.next()) {
                    try {
                        JsonElement el = new JsonParser().parse(rs.getString(2));
                        BuildOrder order = parseOrder(el, key, dim);
                        if (order != null && seen.add(order.id) && out.size() < MAX_ORDERS_PER_FILE) out.add(order);
                    } catch (RuntimeException bad) {
                        GtnhRtsMod.LOG.warn("[Build] Skipping malformed build order row {}: {}", rs.getString(1), bad.toString());
                    }
                }
            }
        }
        return out;
    }

    private static void saveDb(RtsDatabase db, String key, int dim, List<BuildOrder> orders) throws Exception {
        db.tx(c -> {
            try (java.sql.PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM build_orders WHERE world_key = ? AND dim = ?")) {
                ps.setString(1, key);
                ps.setInt(2, dim);
                ps.executeUpdate();
            }
            if (orders != null && !orders.isEmpty()) {
                long now = System.currentTimeMillis();
                try (java.sql.PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO build_orders (id, world_key, dim, seq, json, updated_at) VALUES (?,?,?,?,?,?)")) {
                    int seq = 0;
                    for (BuildOrder o : orders) {
                        if (o == null || o.id == null) continue;
                        ps.setString(1, o.id);
                        ps.setString(2, key);
                        ps.setInt(3, dim);
                        ps.setInt(4, seq++);
                        ps.setString(5, toJson(o).toString());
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
