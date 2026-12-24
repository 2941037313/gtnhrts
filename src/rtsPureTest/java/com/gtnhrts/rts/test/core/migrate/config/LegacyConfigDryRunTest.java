package com.gtnhrts.rts.test.core.migrate.config;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.config.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.migrate.config.*;
import com.gtnhrts.rts.core.module.config.*;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.testkit.RecordingSink;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LegacyConfigDryRunTest {
    static final class Harness {
        final MemoryConfigFileOps ops = new MemoryConfigFileOps();
        final RecordingSink sink = new RecordingSink();
        final ConfigSchemaRegistry registry = new ConfigSchemaRegistry(sink);
        final ConfigServiceImpl config;
        final FileSecretStore secrets;
        final LegacyConfigMapper mapper;
        Harness() {
            registry.register(schema("ai", List.of(
                    option("ai", "rts.ai.core.enabled", ConfigType.BOOL, false, true),
                    option("ai", "rts.ai.core.model", ConfigType.STRING, "gpt-4o-mini", true),
                    option("ai", "rts.ai.core.maxToolRounds", ConfigType.INT, 6, false),
                    option("ai", "rts.ai.core.port", ConfigType.INT, 25575, true))));
            List<ConfigOption> ui = new ArrayList<>();
            ui.add(option("ui", "rts.ui.theme.mode", ConfigType.STRING, "dark", false));
            ui.add(option("ui", "rts.ui.terminal.filter", ConfigType.STRING, "ALL", false));
            ui.add(option("ui", "rts.ui.terminal.sort", ConfigType.STRING, "COUNT", false));
            for (String k : List.of("blurSigma", "tintStrength", "edgeGlow", "bloomStrength")) ui.add(new ConfigOption("rts.ui.glass." + k, ConfigType.DOUBLE, k.equals("bloomStrength") ? 0.0 : k.equals("tintStrength") ? 0.12 : k.equals("edgeGlow") ? 0.90 : 0.75, null, null, Set.of(ConfigScope.GLOBAL), false, false, new ModuleId("ui"), "label"));
            for (String k : List.of("iosBlurLevel", "transparency")) ui.add(new ConfigOption("rts.ui.glass." + k, ConfigType.INT, k.equals("iosBlurLevel") ? 4 : 76, null, null, Set.of(ConfigScope.GLOBAL), false, false, new ModuleId("ui"), "label"));
            ui.add(option("ui", "rts.ui.glass.frostOnly", ConfigType.BOOL, false, false));
            ui.add(new ConfigOption("rts.ui.island.style", ConfigType.INT, 6, null, null, Set.of(ConfigScope.GLOBAL), false, false, new ModuleId("ui"), "label"));
            for (String k : List.of("rotate", "showFps", "showPing", "showClock")) ui.add(option("ui", "rts.ui.island." + k, ConfigType.BOOL, true, false));
            ui.add(option("ui", "rts.ui.hud.neiSidebars", ConfigType.BOOL, true, false));
            ui.add(option("ui", "rts.ui.hud.builderNeiSidebars", ConfigType.BOOL, false, false));
            ui.add(option("ui", "rts.ui.scale.commanderWidthPercent", ConfigType.INT, 66, false));
            ui.add(option("ui", "rts.ui.animation.enabled", ConfigType.BOOL, true, false));
            registry.register(schema("ui", ui));
            List<ConfigOption> arch = new ArrayList<>();
            for (String k : List.of("placeBlockGhostAnimation", "destroyBlockGhostAnimation", "wireframePreview", "rangeDestroySkeleton", "inventoryRtsButton")) arch.add(option("architect", "rts.architect.visual." + k, ConfigType.BOOL, true, false));
            for (String k : List.of("blockGhostPreview", "placeWireframeAnimation", "destroyWireframeAnimation")) arch.add(option("architect", "rts.architect.visual." + k, ConfigType.BOOL, false, false));
            arch.add(option("architect", "rts.architect.confirm.keyboardBatchConfirm", ConfigType.BOOL, true, false));
            registry.register(schema("architect", arch));
            config = new ConfigServiceImpl(registry, ops, new FileSecretStore(ops), sink);
            secrets = new FileSecretStore(ops);
            mapper = new LegacyConfigMapper(config, secrets);
        }
        static ConfigOption option(String owner, String key, ConfigType type, Object def, boolean restart) {
            return new ConfigOption(key, type, def, null, null, Set.of(ConfigScope.GLOBAL), false, restart, new ModuleId(owner), key + ".label");
        }
        static ConfigSchema schema(String owner, List<ConfigOption> options) {
            ModuleId id = new ModuleId(owner);
            return new ConfigSchema() {
                @Override public ModuleId owner() { return id; }
                @Override public int version() { return 1; }
                @Override public List<ConfigOption> options() { return options; }
            };
        }
    }
    static LegacyConfigValue value(String key, String value) { return new LegacyConfigValue(key, value, "test"); }

    @Test
    void authoritativeMapCoversAllLegacyFieldsAndDryRunNeverWrites() {
        assertEquals(68, LegacyKeyMap.rtsConfigCount());
        assertEquals(39, LegacyKeyMap.rtsBuildingCount());
        assertEquals(107, LegacyKeyMap.totalCount());
        assertEquals(107, LegacyKeyMap.all().stream().map(LegacyKeyMap.Mapping::oldKey).distinct().count());
        assertEquals("ai.aiLocalServerToken", LegacyKeyMap.normalizeKey("B:aiToken"));
        assertEquals("ui.uiThemeId", LegacyKeyMap.normalizeKey("ui.uiThemeId"));
        assertEquals("legacy.stationScanRadius", LegacyKeyMap.normalizeKey("B:stationScanRadius"));
        assertTrue(LegacyKeyMap.find("B:aiLocalServerToken").isPresent());
        assertTrue(LegacyKeyMap.find("rendering.useBlockGhostPreview").isPresent());
        for (LegacyKeyMap.Mapping m : LegacyKeyMap.all()) {
            if (m.destination() == LegacyKeyMap.Destination.CONFIG) {
                assertEquals(4, m.target().split("\\.").length, m.target());
                assertEquals("rts", m.target().split("\\.")[0]);
            }
        }
        Harness h = new Harness();
        LegacyConfigReport report = h.mapper.plan("dry", 1000, List.of(
                value("B:aiLocalServerEnabled", "true"),
                value("ai.aiApiEnabled", "true"),
                value("ui.uiThemeId", "trm-dark"),
                value("ui.uiGlassBlurSigma", "0.75"),
                value("ai.aiLocalServerPort", "70000"),
                value("ui.uiGlassTintStrength", "red"),
                value("ui.uiStorage", "unused"),
                value("ai.aiModel", "custom-local-model"),
                value("ui.uiCommanderWidthPercent", "70"),
                value("foo", "bar")));
        assertFalse(report.applied());
        assertTrue(h.ops.files().isEmpty());
        assertEquals(0, h.config.snapshot().revision());
        assertEquals(4, report.entries().stream().filter(e -> e.status() == LegacyConfigReport.Status.SKIPPED_DEFAULT).count());
        assertEquals(2, report.count(LegacyConfigReport.Status.REJECTED));
        assertEquals(List.of("value-above-max", "invalid-double"), report.withStatus(LegacyConfigReport.Status.REJECTED).stream().map(LegacyConfigReport.Entry::reason).toList());
        assertEquals(List.of("ai.aiModel", "ui.uiCommanderWidthPercent"), report.withStatus(LegacyConfigReport.Status.MIGRATE).stream().map(LegacyConfigReport.Entry::oldKey).toList());
        assertEquals(LegacyConfigReport.Status.UNKNOWN, report.entries().get(report.entries().size() - 1).status());
        assertEquals("bar", report.unknownKeys().get("foo"));
        String json = report.summaryJson();
        assertTrue(json.contains("\"dry\":0") || json.contains("\"applied\":false"));
        assertEquals(5, LegacyKeyMap.Destination.values().length);
    }

    @Test
    void oldUiStateOnlyMigratesPreferencesAndRejectsInvalidValues() {
        LegacyUiStateMapper.MemoryPreferences prefs = new LegacyUiStateMapper.MemoryPreferences();
        LegacyUiStateMapper ui = new LegacyUiStateMapper(prefs, "B"::equals);
        Map<String, String> state = new LinkedHashMap<>();
        state.put("theme", "trm-dark");
        state.put("ui.lastPage", "planner");
        state.put("ui.page.planner", "layout");
        state.put("ui.columnWidth.planner", "240");
        state.put("keybind.openTerminal", "G");
        state.put("keybind.priority", "B");
        state.put("keybindings.otherMod", "K");
        state.put("tasks", "[{\"id\":\"must-not-migrate\"}]");
        state.put("storageCache", "{\"items\":1}");
        state.put("ui.page.bad name", "x");
        LegacyConfigReport plan = ui.plan("ui-dry", 2000, state);
        assertFalse(plan.applied());
        assertTrue(prefs.snapshot().isEmpty());
        assertEquals(4, plan.count(LegacyConfigReport.Status.MIGRATE));
        assertEquals(List.of("rts.ui.page.lastPage", "rts.ui.page.planner", "rts.ui.page.planner.width", "rts.keybinds.openTerminal"),
                plan.withStatus(LegacyConfigReport.Status.MIGRATE).stream().map(LegacyConfigReport.Entry::newKey).toList());
        assertEquals(1, plan.count(LegacyConfigReport.Status.CONFLICT));
        assertEquals("keybind-conflict-other-mod", plan.withStatus(LegacyConfigReport.Status.CONFLICT).get(0).reason());
        assertEquals(1, plan.count(LegacyConfigReport.Status.REJECTED));
        assertEquals(4, plan.count(LegacyConfigReport.Status.UNSUPPORTED));
        assertTrue(plan.unknownKeys().isEmpty());
        assertFalse(plan.summaryJson().contains("must-not-migrate"));
        // Invalid width in a second state map is rejected rather than truncated.
        Map<String, String> bad = Map.of("ui.columnWidth.planner", "99999");
        assertEquals("width-out-of-range", new LegacyUiStateMapper(new LegacyUiStateMapper.MemoryPreferences()).plan("bad", 1, bad).withStatus(LegacyConfigReport.Status.REJECTED).get(0).reason());
    }
}
