package com.rtsforeman.legacy.building.power;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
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
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * S4 P2：供电工单持久化。按 world + dim 保存到
 * {@code config/gtnhrts/power/<worldKey>_d<dim>.json}（仿 {@code BuildOrderStore}）。
 *
 * <p>JSON 手写读写；单条损坏只跳过该条，文件整体损坏返回空列表并记日志，不让游戏崩溃。
 * 保存采用「写 .tmp → 原子替换」。计划（routes / 每格 faceMask / cellAmps / cellCableIds / shortages）
 * 一并快照，重登后可续跑 PLACING/VERIFYING；投影本身不持久化，由管理器按计划重建。</p>
 */
public final class PowerTicketStore {
    public static final int SCHEMA_VERSION = 1;
    private static final int MAX_TICKETS_PER_FILE = 200;
    private static final PowerTicketStore INSTANCE = new PowerTicketStore(null);

    /** null = 运行时按 Minecraft.mcDataDir 解析；非 null 为测试/隔离目录。 */
    private final File explicitDir;
    /** 隔离目录模式（测试）下自己打开的小库；null = 用统一 RtsDatabase.get()。 */
    private RtsDatabase isolatedDb;

    public PowerTicketStore(File explicitDir) {
        this.explicitDir = explicitDir;
    }

    public static PowerTicketStore get() {
        return INSTANCE;
    }

    /** 创建绑定到指定目录的独立 store（单测用；不触碰全局单例与 Minecraft 运行时）。 */
    public static PowerTicketStore forDirectory(File dir) {
        return new PowerTicketStore(dir);
    }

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
            return new File(new File(dataDir, "config/gtnhrts"), "power");
        } catch (Throwable ignored) {
            return new File("config/gtnhrts/power");
        }
    }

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

    /** 读取某 world/dim 的工单；缺失/损坏/格式不符时返回空列表（或跳过坏条目），绝不抛出。 */
    public List<PowerTicket> load(String worldKey, int dim) {
        String key = worldKey == null ? "" : worldKey;
        RtsDatabase db = db();
        if (db != null) {
            try {
                List<PowerTicket> fromDb = loadDb(db, key, dim);
                if (!fromDb.isEmpty()) return fromDb;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Power] SQLite load failed: {}", t.toString());
            }
        }
        List<PowerTicket> legacy = loadLegacyFile(key, dim);
        if (db != null && !legacy.isEmpty()) {
            try {
                saveDb(db, key, dim, legacy);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Power] legacy import -> SQLite failed: {}", t.toString());
            }
        }
        return legacy;
    }

    /** 旧 JSON 文件读取（旧存档 / 首次导入 fallback）。 */
    private List<PowerTicket> loadLegacyFile(String key, int dim) {
        List<PowerTicket> out = new ArrayList<>();
        File file = resolveFile(key, dim);
        if (file == null || !file.isFile()) return out;
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return out;
            JsonElement root = new JsonParser().parse(text);
            if (root == null || !root.isJsonObject()) {
                GtnhRtsMod.LOG.warn("[Power] Ignoring power ticket file with invalid root: {}", file);
                return out;
            }
            JsonElement ticketsEl = root.getAsJsonObject().get("tickets");
            if (ticketsEl == null || !ticketsEl.isJsonArray()) {
                GtnhRtsMod.LOG.warn("[Power] Power ticket file has no tickets array: {}", file);
                return out;
            }
            Set<String> seen = new HashSet<>();
            for (JsonElement el : ticketsEl.getAsJsonArray()) {
                try {
                    PowerTicket ticket = parseTicket(el, key, dim);
                    if (ticket != null && seen.add(ticket.id()) && out.size() < MAX_TICKETS_PER_FILE) {
                        out.add(ticket);
                    }
                } catch (RuntimeException bad) {
                    GtnhRtsMod.LOG.warn("[Power] Skipping malformed power ticket in {}: {}",
                            file.getName(), bad.toString());
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Power] Failed to read power tickets {}: {}", file, t.toString());
            return new ArrayList<>();
        }
        return out;
    }

    /** 原子写入某 world/dim 的工单列表；返回是否成功。 */
    public boolean save(String worldKey, int dim, List<PowerTicket> tickets) {
        String key = worldKey == null ? "" : worldKey;
        boolean dbOk = false;
        RtsDatabase db = db();
        if (db != null) {
            try {
                saveDb(db, key, dim, tickets);
                dbOk = true;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Power] SQLite save failed: {}", t.toString());
            }
        }
        boolean fileOk = saveLegacyFile(key, dim, tickets);
        return dbOk || fileOk;
    }

    /** 兼容快照：仍写一份老 JSON（旧版本 / 测试读取用），SQLite 是权威。 */
    private boolean saveLegacyFile(String key, int dim, List<PowerTicket> tickets) {
        File file = resolveFile(key, dim);
        if (file == null) return false;
        String json;
        try {
            json = serialize(key, dim, tickets);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Power] Failed to serialize power tickets: {}", t.toString());
            return false;
        }
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            GtnhRtsMod.LOG.warn("[Power] Cannot create power ticket directory {}", dir);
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
            GtnhRtsMod.LOG.warn("[Power] Failed to save power tickets {}: {}", file, t.toString());
            try {
                Files.deleteIfExists(tmp.toPath());
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    public String serialize(String worldKey, int dim, List<PowerTicket> tickets) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA_VERSION);
        root.addProperty("worldKey", worldKey == null ? "" : worldKey);
        root.addProperty("dim", dim);
        root.addProperty("savedAt", System.currentTimeMillis());
        JsonArray arr = new JsonArray();
        if (tickets != null) for (PowerTicket t : tickets) if (t != null) arr.add(toJson(t));
        root.add("tickets", arr);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    // ------------------------------------------------------------------
    //  model -> JSON
    // ------------------------------------------------------------------

    private static JsonArray triple(int x, int y, int z) {
        JsonArray arr = new JsonArray();
        arr.add(new JsonPrimitive(x));
        arr.add(new JsonPrimitive(y));
        arr.add(new JsonPrimitive(z));
        return arr;
    }

    private static JsonArray triple(BlockPos3 p) {
        return p == null ? null : triple(p.x, p.y, p.z);
    }

    private static JsonObject toJson(PowerTicket t) {
        JsonObject o = new JsonObject();
        o.addProperty("id", t.id());
        o.addProperty("worldKey", t.worldKey());
        o.addProperty("dim", t.dim());
        o.addProperty("ownerOrderId", t.ownerOrderId() == null ? "" : t.ownerOrderId());
        o.addProperty("createdAt", t.createdAt());
        o.addProperty("updatedAt", t.updatedAt());
        if (t.stationPos() == null) o.add("stationPos", JsonNull.INSTANCE);
        else o.add("stationPos", triple(t.stationPos()));
        o.addProperty("recipeHint", t.recipeHint());
        o.addProperty("recipeMinTier", t.recipeMinTier());
        o.addProperty("recipeEut", t.recipeEut());
        o.addProperty("state", t.state().name());
        o.addProperty("attempts", t.attempts());
        o.addProperty("nextRetryAt", t.nextRetryAt());
        o.addProperty("lastError", t.lastError());
        o.addProperty("detail", t.detail());
        JsonArray sinks = new JsonArray();
        for (PowerDemand d : t.sinks()) sinks.add(demandToJson(d));
        o.add("sinks", sinks);
        o.add("plan", t.plan() == null ? JsonNull.INSTANCE : planToJson(t.plan()));
        JsonArray placed = new JsonArray();
        for (BlockPos3 p : t.placedCables()) placed.add(triple(p));
        o.add("placedCables", placed);
        o.add("verification", t.verification() == null ? JsonNull.INSTANCE : verificationToJson(t.verification()));
        return o;
    }

    private static JsonObject demandToJson(PowerDemand d) {
        JsonObject o = new JsonObject();
        o.add("sinkPos", triple(d.sinkPos));
        o.addProperty("label", d.label);
        o.addProperty("tier", d.tier);
        o.addProperty("voltage", d.voltage);
        o.addProperty("amps", d.amps);
        o.addProperty("euPerTick", d.euPerTick);
        o.addProperty("estimated", d.estimated);
        o.addProperty("demandSource", d.demandSource);
        o.addProperty("acceptSides", d.acceptSides);
        return o;
    }

    private static JsonObject routeToJson(PowerRoute r) {
        JsonObject o = new JsonObject();
        o.add("sourcePos", triple(r.sourcePos));
        o.addProperty("sourceSide", r.sourceSide);
        o.add("sinkPos", triple(r.sinkPos));
        o.addProperty("sinkSide", r.sinkSide);
        JsonArray cells = new JsonArray();
        for (BlockPos3 c : r.cells) cells.add(triple(c));
        o.add("cells", cells);
        JsonArray masks = new JsonArray();
        for (int m : r.faceMask) masks.add(new JsonPrimitive(m));
        o.add("faceMask", masks);
        o.addProperty("cableId", r.cableId);
        o.addProperty("amps", r.amps);
        o.addProperty("hops", r.hops);
        o.addProperty("deliveredEuT", r.deliveredEuT);
        o.addProperty("sharesTrunk", r.sharesTrunk);
        o.addProperty("euPerTick", r.euPerTick);
        o.addProperty("voltage", r.voltage);
        return o;
    }

    private static JsonObject shortageToJson(Shortage s) {
        JsonObject o = new JsonObject();
        o.addProperty("code", s.code.name());
        o.add("sinkPos", s.sinkPos == null ? JsonNull.INSTANCE : triple(s.sinkPos));
        o.add("sourcePos", s.sourcePos == null ? JsonNull.INSTANCE : triple(s.sourcePos));
        o.addProperty("needed", s.needed);
        o.addProperty("have", s.have);
        o.addProperty("detail", s.detail);
        return o;
    }

    private static JsonObject planToJson(PowerPlan plan) {
        JsonObject o = new JsonObject();
        o.addProperty("demandEuT", plan.demandEuT);
        o.addProperty("reservedEuT", plan.reservedEuT);
        o.addProperty("maxTier", plan.maxTier);
        JsonArray routes = new JsonArray();
        for (PowerRoute r : plan.routes) routes.add(routeToJson(r));
        o.add("routes", routes);
        JsonObject needs = new JsonObject();
        for (Map.Entry<String, Integer> e : plan.itemNeeds.entrySet()) {
            needs.addProperty(e.getKey(), e.getValue());
        }
        o.add("itemNeeds", needs);
        JsonArray amps = new JsonArray();
        for (Map.Entry<BlockPos3, Integer> e : plan.ampReservations.entrySet()) {
            JsonObject a = new JsonObject();
            a.add("pos", triple(e.getKey()));
            a.addProperty("amps", e.getValue());
            amps.add(a);
        }
        o.add("ampReservations", amps);
        JsonArray shortages = new JsonArray();
        for (Shortage s : plan.shortages) shortages.add(shortageToJson(s));
        o.add("shortages", shortages);
        JsonArray cellAmps = new JsonArray();
        for (Map.Entry<BlockPos3, Integer> e : plan.cellAmps.entrySet()) {
            JsonObject a = new JsonObject();
            a.add("pos", triple(e.getKey()));
            a.addProperty("amps", e.getValue());
            cellAmps.add(a);
        }
        o.add("cellAmps", cellAmps);
        JsonArray cellIds = new JsonArray();
        for (Map.Entry<BlockPos3, String> e : plan.cellCableIds.entrySet()) {
            JsonObject a = new JsonObject();
            a.add("pos", triple(e.getKey()));
            a.addProperty("cableId", e.getValue());
            cellIds.add(a);
        }
        o.add("cellCableIds", cellIds);
        return o;
    }

    private static JsonObject verificationToJson(PowerVerification v) {
        JsonObject o = new JsonObject();
        o.addProperty("verdict", v.verdict.name());
        o.addProperty("deliveredEuT", v.deliveredEuT);
        o.addProperty("maxHops", v.maxHops);
        o.addProperty("sourceActiveAt", v.sourceActiveAt);
        o.addProperty("checkedAt", v.checkedAt);
        o.addProperty("detail", v.detail);
        return o;
    }

    // ------------------------------------------------------------------
    //  JSON -> model
    // ------------------------------------------------------------------

    private static PowerTicket parseTicket(JsonElement el, String fallbackWorldKey, int fallbackDim) {
        if (el == null || !el.isJsonObject()) throw new IllegalArgumentException("ticket is not an object");
        JsonObject o = el.getAsJsonObject();
        String id = str(o, "id", "");
        if (id.trim().isEmpty()) throw new IllegalArgumentException("missing id");
        String worldKey = str(o, "worldKey", fallbackWorldKey);
        int dim = intVal(o, "dim", fallbackDim);
        String ownerOrderId = str(o, "ownerOrderId", "");
        List<PowerDemand> sinks = new ArrayList<>();
        JsonElement sinksEl = o.get("sinks");
        if (sinksEl != null && sinksEl.isJsonArray()) {
            for (JsonElement se : sinksEl.getAsJsonArray()) {
                PowerDemand d = demandFromJson(se);
                if (d != null) sinks.add(d);
            }
        }
        if (sinks.isEmpty()) throw new IllegalArgumentException("ticket has no sinks");
        BlockPos3 stationPos = readPos(o.get("stationPos"));
        long createdAt = longVal(o, "createdAt", 0L);
        long updatedAt = longVal(o, "updatedAt", createdAt);
        PowerTicket.State state = PowerTicket.State.valueOf(str(o, "state", "PLANNING")
                .trim().toUpperCase(java.util.Locale.ROOT));
        int attempts = Math.max(0, intVal(o, "attempts", 0));
        long nextRetryAt = Math.max(0L, longVal(o, "nextRetryAt", 0L));
        String lastError = str(o, "lastError", "");
        String detail = str(o, "detail", "");
        PowerPlan plan = planFromJson(o.get("plan"));
        List<BlockPos3> placed = new ArrayList<>();
        JsonElement placedEl = o.get("placedCables");
        if (placedEl != null && placedEl.isJsonArray()) {
            for (JsonElement pe : placedEl.getAsJsonArray()) {
                BlockPos3 p = readPos(pe);
                if (p != null) placed.add(p);
            }
        }
        PowerVerification verification = verificationFromJson(o.get("verification"));
        String recipeHint = str(o, "recipeHint", "");
        int recipeMinTier = Math.max(0, intVal(o, "recipeMinTier", 0));
        long recipeEut = Math.max(-1L, longVal(o, "recipeEut", -1L));
        return PowerTicket.restore(id.trim(), worldKey, dim, ownerOrderId, sinks, stationPos, createdAt, updatedAt,
                state, attempts, nextRetryAt, lastError, detail, plan, placed, verification,
                recipeHint, recipeMinTier, recipeEut);
    }

    private static PowerDemand demandFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        BlockPos3 sink = readPos(o.get("sinkPos"));
        if (sink == null) return null;
        return new PowerDemand(sink, str(o, "label", ""), intVal(o, "tier", 0), intVal(o, "voltage", 0),
                Math.max(1, intVal(o, "amps", 1)), Math.max(0L, longVal(o, "euPerTick", 0L)),
                boolVal(o, "estimated", false), str(o, "demandSource", ""),
                intVal(o, "acceptSides", PowerDirs.ALL));
    }

    private static PowerPlan planFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        List<PowerRoute> routes = new ArrayList<>();
        JsonElement routesEl = o.get("routes");
        if (routesEl != null && routesEl.isJsonArray()) {
            for (JsonElement re : routesEl.getAsJsonArray()) {
                try {
                    PowerRoute r = routeFromJson(re);
                    if (r != null) routes.add(r);
                } catch (RuntimeException ignored) {
                    // 坏路线跳过；其格不进入计划（验证时会报缺线而不是假装成功）
                }
            }
        }
        Map<String, Integer> needs = new TreeMap<>();
        JsonElement needsEl = o.get("itemNeeds");
        if (needsEl != null && needsEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : needsEl.getAsJsonObject().entrySet()) {
                try {
                    int n = e.getValue().getAsInt();
                    if (n > 0) needs.put(e.getKey(), n);
                } catch (RuntimeException ignored) {
                }
            }
        }
        Map<BlockPos3, Integer> ampReservations = new LinkedHashMap<>();
        JsonElement ampsEl = o.get("ampReservations");
        if (ampsEl != null && ampsEl.isJsonArray()) {
            for (JsonElement ae : ampsEl.getAsJsonArray()) {
                BlockPos3 pos = ae != null && ae.isJsonObject() ? readPos(ae.getAsJsonObject().get("pos")) : null;
                if (pos == null) continue;
                int amps = intVal(ae.getAsJsonObject(), "amps", 0);
                if (amps > 0) ampReservations.put(pos, amps);
            }
        }
        List<Shortage> shortages = new ArrayList<>();
        JsonElement shortagesEl = o.get("shortages");
        if (shortagesEl != null && shortagesEl.isJsonArray()) {
            for (JsonElement se : shortagesEl.getAsJsonArray()) {
                Shortage s = shortageFromJson(se);
                if (s != null) shortages.add(s);
            }
        }
        Map<BlockPos3, Integer> cellAmps = new LinkedHashMap<>();
        Map<BlockPos3, String> cellIds = new LinkedHashMap<>();
        JsonElement cellAmpsEl = o.get("cellAmps");
        if (cellAmpsEl != null && cellAmpsEl.isJsonArray()) {
            for (JsonElement ae : cellAmpsEl.getAsJsonArray()) {
                if (ae == null || !ae.isJsonObject()) continue;
                BlockPos3 pos = readPos(ae.getAsJsonObject().get("pos"));
                int amps = intVal(ae.getAsJsonObject(), "amps", 0);
                if (pos != null && amps > 0) cellAmps.put(pos, amps);
            }
        }
        JsonElement cellIdsEl = o.get("cellCableIds");
        if (cellIdsEl != null && cellIdsEl.isJsonArray()) {
            for (JsonElement ce : cellIdsEl.getAsJsonArray()) {
                if (ce == null || !ce.isJsonObject()) continue;
                BlockPos3 pos = readPos(ce.getAsJsonObject().get("pos"));
                String cableId = str(ce.getAsJsonObject(), "cableId", "");
                if (pos != null && !cableId.isEmpty()) cellIds.put(pos, cableId);
            }
        }
        // 旧/残缺数据：cellAmps / cellCableIds 缺失时从 routes 推导（共享干线电流按路线叠加）。
        if (routes.size() > 0 && (cellAmps.isEmpty() || cellIds.isEmpty())) {
            for (PowerRoute r : routes) {
                for (BlockPos3 c : r.cells) {
                    if (cellIds.isEmpty()) cellIds.putIfAbsent(c, r.cableId);
                    if (cellAmps.isEmpty()) {
                        Integer old = cellAmps.get(c);
                        cellAmps.put(c, old == null ? r.amps : old + r.amps);
                    }
                }
            }
            if (cellIds.isEmpty()) {
                for (PowerRoute r : routes) for (BlockPos3 c : r.cells) cellIds.putIfAbsent(c, r.cableId);
            }
        }
        return new PowerPlan(routes, needs, ampReservations, shortages,
                Math.max(0L, longVal(o, "demandEuT", 0L)), Math.max(0L, longVal(o, "reservedEuT", 0L)),
                Math.max(0, intVal(o, "maxTier", 0)), cellAmps, cellIds);
    }

    private static PowerRoute routeFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        BlockPos3 source = readPos(o.get("sourcePos"));
        BlockPos3 sink = readPos(o.get("sinkPos"));
        if (source == null || sink == null) return null;
        JsonElement cellsEl = o.get("cells");
        if (cellsEl == null || !cellsEl.isJsonArray()) return null;
        List<BlockPos3> cells = new ArrayList<>();
        for (JsonElement ce : cellsEl.getAsJsonArray()) {
            BlockPos3 c = readPos(ce);
            if (c == null) return null;
            cells.add(c);
        }
        if (cells.isEmpty()) return null;
        JsonElement masksEl = o.get("faceMask");
        if (masksEl == null || !masksEl.isJsonArray()) return null;
        JsonArray masksArr = masksEl.getAsJsonArray();
        if (masksArr.size() != cells.size()) return null;
        int[] masks = new int[cells.size()];
        for (int i = 0; i < masks.length; i++) {
            try {
                masks[i] = masksArr.get(i).getAsInt();
            } catch (RuntimeException bad) {
                return null;
            }
        }
        String cableId = str(o, "cableId", "");
        if (cableId.isEmpty()) return null;
        return new PowerRoute(source, intVal(o, "sourceSide", 0), sink, intVal(o, "sinkSide", 0), cells, masks,
                cableId, Math.max(1, intVal(o, "amps", 1)), Math.max(cells.size(), intVal(o, "hops", cells.size())),
                Math.max(0L, longVal(o, "deliveredEuT", 0L)), boolVal(o, "sharesTrunk", false),
                Math.max(0L, longVal(o, "euPerTick", 0L)), Math.max(0, intVal(o, "voltage", 0)));
    }

    private static Shortage shortageFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        Shortage.Code code = Shortage.Code.valueOf(str(o, "code", "NO_ROUTE").trim().toUpperCase(java.util.Locale.ROOT));
        return new Shortage(code, readPos(o.get("sinkPos")), readPos(o.get("sourcePos")),
                longVal(o, "needed", 0L), longVal(o, "have", 0L), str(o, "detail", ""));
    }

    private static PowerVerification verificationFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        PowerVerification.Verdict verdict;
        try {
            verdict = PowerVerification.Verdict.valueOf(str(o, "verdict", "UNKNOWN")
                    .trim().toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException bad) {
            verdict = PowerVerification.Verdict.UNKNOWN;
        }
        return new PowerVerification(verdict, longVal(o, "deliveredEuT", 0L), intVal(o, "maxHops", 0),
                longVal(o, "sourceActiveAt", 0L), longVal(o, "checkedAt", 0L), str(o, "detail", ""));
    }

    // ------------------------------------------------------------------
    //  JSON helpers（容错：类型不符一律取默认值）
    // ------------------------------------------------------------------

    private static BlockPos3 readPos(JsonElement e) {
        if (e == null || !e.isJsonArray()) return null;
        JsonArray arr = e.getAsJsonArray();
        if (arr.size() < 3) return null;
        try {
            return new BlockPos3(arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt());
        } catch (RuntimeException ignored) {
            return null;
        }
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

    // 保留给将来从 Collection<BlockPos3> 直接写 JSON 的小工具（当前未用）。
    static JsonArray positions(Collection<BlockPos3> positions) {
        JsonArray arr = new JsonArray();
        if (positions != null) for (BlockPos3 p : positions) if (p != null) arr.add(triple(p));
        return arr;
    }

    // ------------------------------------------------------------------ SQLite (power_tickets)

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

    private static List<PowerTicket> loadDb(RtsDatabase db, String key, int dim) throws Exception {
        List<PowerTicket> out = new ArrayList<>();
        try (java.sql.PreparedStatement ps = db.connection().prepareStatement(
                "SELECT id, json FROM power_tickets WHERE world_key = ? AND dim = ? ORDER BY seq ASC")) {
            ps.setString(1, key);
            ps.setInt(2, dim);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                Set<String> seen = new HashSet<>();
                while (rs.next()) {
                    try {
                        JsonElement el = new JsonParser().parse(rs.getString(2));
                        PowerTicket t = parseTicket(el, key, dim);
                        if (t != null && seen.add(t.id()) && out.size() < MAX_TICKETS_PER_FILE) out.add(t);
                    } catch (RuntimeException bad) {
                        GtnhRtsMod.LOG.warn("[Power] Skipping malformed power ticket row {}: {}", rs.getString(1), bad.toString());
                    }
                }
            }
        }
        return out;
    }

    private static void saveDb(RtsDatabase db, String key, int dim, List<PowerTicket> tickets) throws Exception {
        db.tx(c -> {
            try (java.sql.PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM power_tickets WHERE world_key = ? AND dim = ?")) {
                ps.setString(1, key);
                ps.setInt(2, dim);
                ps.executeUpdate();
            }
            if (tickets != null && !tickets.isEmpty()) {
                long now = System.currentTimeMillis();
                try (java.sql.PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO power_tickets (id, world_key, dim, seq, json, updated_at) VALUES (?,?,?,?,?,?)")) {
                    int seq = 0;
                    for (PowerTicket t : tickets) {
                        if (t == null || t.id() == null) continue;
                        ps.setString(1, t.id());
                        ps.setString(2, key);
                        ps.setInt(3, dim);
                        ps.setInt(4, seq++);
                        ps.setString(5, toJson(t).toString());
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
