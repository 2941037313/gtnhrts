package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import java.util.*;

/** Frozen C08 30-tool compatibility table. Mapping is declarative: no legacy executor or direct world access. */
public final class LegacyToolRoutes {
    public record Mapping(String legacyName, ToolRisk risk, boolean controlOnly, String targetCommand, String taskKind) {}
    private static final Map<String, Mapping> BY_NAME = new LinkedHashMap<>();
    private static void read(String n, String command) { add(n, ToolRisk.READ_ONLY, false, command, ""); }
    private static void write(String n, String task) { add(n, ToolRisk.MUTATING, false, "command.submit:" + task, task); }
    private static void add(String n, ToolRisk risk, boolean control, String target, String task) {
        Mapping m = new Mapping(n, risk, control, target, task); if (BY_NAME.put(n, m) != null) throw new IllegalStateException("duplicate legacy tool");
    }
    static {
        read("get_status", "query.status"); read("search_items", "query.items.search"); read("get_stock", "query.storage.stock");
        read("scan_stations", "query.stations.scan"); read("index_storages", "query.storage.index"); read("plan_craft", "query.craft.preview");
        read("crops_preview_mutation", "query.crops.preview"); read("oresim_find_veins", "query.oresim.veins"); read("oresim_find_oil", "query.oresim.oil");
        read("list_production_lines", "query.production.list"); read("quest_status", "query.quest.status"); read("quest_detect", "query.quest.detect");
        for (String n : List.of("start_craft", "fetch_item", "deposit_surplus", "place_projection", "structurelib_autobuild", "demolish_blocks",
                "configure_storage", "manage_passive_blacklist", "resume_interrupted_job", "cleanup_machine", "crops_control", "bees_control",
                "tc4_solve_research", "oresim_mine_vein", "walk_to", "quest_checkbox", "quest_submit")) write(n, n);
        add("stop_all", ToolRisk.CONTROL, true, "command.control:stop_all", "");
    }
    private LegacyToolRoutes() {}
    public static Optional<Mapping> find(String legacyName) { return Optional.ofNullable(BY_NAME.get(legacyName)); }
    public static Mapping require(String legacyName) {
        Mapping m = BY_NAME.get(legacyName); if (m == null) throw new IllegalArgumentException(HttpApiError.TOOL_UNKNOWN); return m;
    }
    public static List<Mapping> all() { return List.copyOf(BY_NAME.values()); }
    public static boolean getAllowed(Mapping mapping) { return mapping.risk() == ToolRisk.READ_ONLY; }
    public static long count(ToolRisk risk) { return BY_NAME.values().stream().filter(m -> m.risk() == risk).count(); }
}
