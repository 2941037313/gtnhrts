package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import java.math.BigDecimal;
import java.util.*;

/** Frozen C08 30-tool compatibility table + declarative argument schemas/CommandDTO. Never calls a legacy executor. */
public final class LegacyToolRoutes {
    public enum Kind { STRING, INT, BOOL, ENUM }
    public record Field(Kind kind, boolean required, int maxLength, long min, long max, Set<String> allowed) {
        public Field {
            Objects.requireNonNull(kind, "kind"); allowed = allowed == null ? Set.of() : Set.copyOf(allowed);
            if (kind == Kind.ENUM && allowed.isEmpty()) throw new IllegalArgumentException("enum fields need allowed values");
        }
    }
    public record Schema(Map<String, Field> fields) {
        public Schema {
            Objects.requireNonNull(fields, "fields"); LinkedHashMap<String, Field> copy = new LinkedHashMap<>();
            for (var e : fields.entrySet()) {
                if (!e.getKey().matches("[a-z][A-Za-z0-9_]{0,31}") || e.getValue() == null) throw new IllegalArgumentException("invalid schema field");
                copy.put(e.getKey(), e.getValue());
            }
            fields = Collections.unmodifiableMap(copy);
        }
        public static Schema none() { return new Schema(Map.of()); }
        public static Schema of(Object... namesAndFields) {
            if ((namesAndFields.length & 1) != 0) throw new IllegalArgumentException("field pairs"); HashMap<String, Field> m = new HashMap<>();
            for (int i = 0; i < namesAndFields.length; i += 2) m.put((String) namesAndFields[i], (Field) namesAndFields[i + 1]); return new Schema(m);
        }
        /** JSON types are checked before canonical scalar string conversion; unknown keys/missing required fail closed. */
        public Map<String, String> normalize(Json value) {
            if (value == null || value instanceof Json.Nil) value = new Json.Obj(Map.of());
            if (!(value instanceof Json.Obj obj)) throw invalid();
            for (String key : obj.fields().keySet()) if (!fields.containsKey(key)) throw invalid();
            TreeMap<String, String> out = new TreeMap<>();
            for (var e : fields.entrySet()) {
                Json raw = obj.fields().get(e.getKey()); Field f = e.getValue();
                if (raw == null || raw instanceof Json.Nil) { if (f.required()) throw invalid(); continue; }
                String text;
                if (f.kind() == Kind.STRING) {
                    if (!(raw instanceof Json.Str s)) throw invalid(); text = s.value();
                    if (text.isEmpty() || text.length() > f.maxLength() || text.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) throw invalid();
                } else if (f.kind() == Kind.ENUM) {
                    if (!(raw instanceof Json.Str s) || !f.allowed().contains(s.value())) throw invalid(); text = s.value();
                } else if (f.kind() == Kind.BOOL) {
                    if (!(raw instanceof Json.Bool b)) throw invalid(); text = Boolean.toString(b.value());
                } else {
                    if (!(raw instanceof Json.Num n)) throw invalid();
                    final long parsed; try { parsed = n.value().longValueExact(); } catch (ArithmeticException bad) { throw invalid(); }
                    if (parsed < f.min() || parsed > f.max()) throw invalid(); text = Long.toString(parsed);
                }
                out.put(e.getKey(), text);
            }
            return Collections.unmodifiableMap(out);
        }
        public Map<String, String> normalizeStrings(Map<String, String> raw) {
            if (raw == null) throw invalid(); LinkedHashMap<String, Json> converted = new LinkedHashMap<>();
            for (var e : raw.entrySet()) {
                if (e.getValue() == null) throw invalid(); Field f = fields.get(e.getKey());
                if (f == null) throw invalid();
                converted.put(e.getKey(), switch (f.kind()) {
                    case BOOL -> { if (!e.getValue().equals("true") && !e.getValue().equals("false")) throw invalid(); yield new Json.Bool(Boolean.parseBoolean(e.getValue())); }
                    case INT -> { try { yield new Json.Num(new BigDecimal(e.getValue())); } catch (NumberFormatException bad) { throw invalid(); } }
                    default -> new Json.Str(e.getValue());
                });
            }
            return normalize(new Json.Obj(Collections.unmodifiableMap(converted)));
        }
        private static IllegalArgumentException invalid() { return new IllegalArgumentException(HttpApiError.ARGS); }
    }
    /** Only a normalized scalar DTO; no executable legacy class, world handle or raw input is retained. */
    public record CommandDto(String legacyName, ToolRisk risk, String commandName, String taskKind, boolean controlOnly, Map<String, String> args) {
        public CommandDto { args = Map.copyOf(args); }
    }
    public record Mapping(String legacyName, ToolRisk risk, boolean controlOnly, String targetCommand, String taskKind, Schema schema) {
        public CommandDto dto(Map<String, String> rawArgs) { return new CommandDto(legacyName, risk, targetCommand, taskKind, controlOnly, schema.normalizeStrings(rawArgs)); }
        public CommandDto dtoJson(Json args) { return new CommandDto(legacyName, risk, targetCommand, taskKind, controlOnly, schema.normalize(args)); }
    }
    private static final Map<String, Mapping> BY_NAME = new LinkedHashMap<>();
    private static Field str(boolean req, int max) { return new Field(Kind.STRING, req, max, 0, 0, Set.of()); }
    private static Field integer(boolean req, long min, long max) { return new Field(Kind.INT, req, 0, min, max, Set.of()); }
    private static Field bool(boolean req) { return new Field(Kind.BOOL, req, 0, 0, 0, Set.of()); }
    private static Field enumerate(boolean req, String... values) { return new Field(Kind.ENUM, req, 0, 0, 0, Set.of(values)); }
    private static void add(String n, ToolRisk risk, boolean control, String target, String task, Schema schema) {
        Mapping m = new Mapping(n, risk, control, target, task, schema); if (BY_NAME.put(n, m) != null) throw new IllegalStateException("duplicate legacy tool");
    }
    static {
        add("get_status", ToolRisk.READ_ONLY, false, "query.status", "", Schema.none());
        add("search_items", ToolRisk.READ_ONLY, false, "query.items.search", "", Schema.of("query", str(true, 128), "limit", integer(false, 1, 200), "page", integer(false, 0, 1000)));
        add("get_stock", ToolRisk.READ_ONLY, false, "query.storage.stock", "", Schema.of("item", str(true, 128)));
        add("scan_stations", ToolRisk.READ_ONLY, false, "query.stations.scan", "", Schema.of("radius", integer(false, 1, 128)));
        add("index_storages", ToolRisk.READ_ONLY, false, "query.storage.index", "", Schema.of("limit", integer(false, 1, 200)));
        add("plan_craft", ToolRisk.READ_ONLY, false, "query.craft.preview", "", Schema.of("recipe", str(true, 128), "quantity", integer(false, 1, 1_000_000)));
        add("crops_preview_mutation", ToolRisk.READ_ONLY, false, "query.crops.preview", "", Schema.of("species", str(true, 128), "mutation", str(false, 128)));
        add("oresim_find_veins", ToolRisk.READ_ONLY, false, "query.oresim.veins", "", Schema.of("ore", str(true, 128), "maxDepth", integer(false, 1, 256)));
        add("oresim_find_oil", ToolRisk.READ_ONLY, false, "query.oresim.oil", "", Schema.of("fluid", str(false, 128), "radius", integer(false, 1, 512)));
        add("list_production_lines", ToolRisk.READ_ONLY, false, "query.production.list", "", Schema.of("machine", str(false, 128)));
        add("quest_status", ToolRisk.READ_ONLY, false, "query.quest.status", "", Schema.of("quest", str(true, 128)));
        add("quest_detect", ToolRisk.READ_ONLY, false, "query.quest.detect", "", Schema.of("query", str(false, 128)));
        add("start_craft", ToolRisk.MUTATING, false, "command.submit:start_craft", "start_craft", Schema.of("recipe", str(true, 128), "quantity", integer(false, 1, 1_000_000)));
        add("fetch_item", ToolRisk.MUTATING, false, "command.submit:fetch_item", "fetch_item", Schema.of("item", str(true, 128), "quantity", integer(false, 1, 1_000_000)));
        add("deposit_surplus", ToolRisk.MUTATING, false, "command.submit:deposit_surplus", "deposit_surplus", Schema.of("item", str(true, 128), "quantity", integer(false, 1, 1_000_000)));
        add("place_projection", ToolRisk.MUTATING, false, "command.submit:place_projection", "place_projection", Schema.of("block", str(true, 128), "quantity", integer(false, 1, 4096)));
        add("structurelib_autobuild", ToolRisk.MUTATING, false, "command.submit:structurelib_autobuild", "structurelib_autobuild", Schema.of("structure", str(true, 128), "rotation", enumerate(false, "NONE", "CLOCKWISE_90", "CLOCKWISE_180", "CLOCKWISE_270")));
        add("demolish_blocks", ToolRisk.DESTRUCTIVE, false, "command.submit:demolish_blocks", "demolish_blocks", Schema.of("mode", enumerate(false, "safe", "full")));
        add("configure_storage", ToolRisk.MUTATING, false, "command.submit:configure_storage", "configure_storage", Schema.of("storage", str(true, 128), "enabled", bool(false)));
        add("manage_passive_blacklist", ToolRisk.MUTATING, false, "command.submit:manage_passive_blacklist", "manage_passive_blacklist", Schema.of("action", enumerate(true, "add", "remove"), "species", str(true, 128)));
        add("resume_interrupted_job", ToolRisk.MUTATING, false, "command.submit:resume_interrupted_job", "resume_interrupted_job", Schema.of("job", str(true, 128)));
        add("cleanup_machine", ToolRisk.MUTATING, false, "command.submit:cleanup_machine", "cleanup_machine", Schema.of("machine", str(true, 128), "dropOutputs", bool(false)));
        add("crops_control", ToolRisk.MUTATING, false, "command.submit:crops_control", "crops_control", Schema.of("action", enumerate(true, "harvest", "plant"), "species", str(false, 128)));
        add("bees_control", ToolRisk.MUTATING, false, "command.submit:bees_control", "bees_control", Schema.of("action", enumerate(true, "breed", "harvest"), "species", str(false, 128)));
        add("tc4_solve_research", ToolRisk.MUTATING, false, "command.submit:tc4_solve_research", "tc4_solve_research", Schema.of("research", str(true, 128)));
        add("oresim_mine_vein", ToolRisk.MUTATING, false, "command.submit:oresim_mine_vein", "oresim_mine_vein", Schema.of("ore", str(true, 128), "branches", integer(false, 1, 64)));
        add("walk_to", ToolRisk.MUTATING, false, "command.submit:walk_to", "walk_to", Schema.of("x", integer(true, -30_000_000, 30_000_000), "y", integer(true, -2048, 2048), "z", integer(true, -30_000_000, 30_000_000), "range", integer(false, 1, 256)));
        add("quest_checkbox", ToolRisk.MUTATING, false, "command.submit:quest_checkbox", "quest_checkbox", Schema.of("quest", str(true, 128), "index", integer(true, 0, 255), "checked", bool(false)));
        add("quest_submit", ToolRisk.MUTATING, false, "command.submit:quest_submit", "quest_submit", Schema.of("quest", str(true, 128)));
        add("stop_all", ToolRisk.CONTROL, true, "command.control:stop_all", "", Schema.of("reason", enumerate(false, "user", "emergency")));
    }
    private LegacyToolRoutes() {}
    public static Optional<Mapping> find(String legacyName) { return Optional.ofNullable(legacyName == null ? null : BY_NAME.get(legacyName)); }
    public static Mapping require(String legacyName) {
        Mapping m = find(legacyName).orElse(null); if (m == null) throw new IllegalArgumentException(HttpApiError.TOOL_UNKNOWN); return m;
    }
    public static List<Mapping> all() { return List.copyOf(BY_NAME.values()); }
    public static boolean getAllowed(Mapping mapping) { return mapping.risk() == ToolRisk.READ_ONLY; }
    public static long count(ToolRisk risk) { return BY_NAME.values().stream().filter(m -> m.risk() == risk).count(); }
}
