package com.gtnhrts.rts.ui.page.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ConfigEditorModelTest {
    static final String RAW_SECRET = "synthetic-raw-secret-value-never-display";
    static final class FakeConfig implements ConfigService {
        int writes, reloads;
        public ConfigSnapshot snapshot() { return new ConfigSnapshot(7L, Map.of("rts.core.module.demo.enabled", true, "rts.ui.font.scale", 1.0d, "rts.core.module.workers", 2, "rts.ui.theme.mode", "dark", "rts.ai.token", RAW_SECRET)); }
        public <T> T value(String key, Class<T> type) { throw new AssertionError("settings model must not read raw typed values"); }
        public boolean secretConfigured(String key) { return "rts.ai.token".equals(key); }
        public ConfigUpdate set(String key, Object value) { writes++; throw new AssertionError("UI must only emit commands, not call set"); }
        public void reload() { reloads++; throw new AssertionError("UI must not reload"); }
    }
    static ConfigSchema schema() {
        ModuleId core = new ModuleId("core"), ui = new ModuleId("ui"), ai = new ModuleId("ai");
        List<ConfigOption> options = List.of(
                new ConfigOption("rts.core.module.demo.enabled", ConfigType.BOOL, true, null, null, Set.of(ConfigScope.GLOBAL), false, false, core, "rts.settings.demo.enabled"),
                new ConfigOption("rts.ui.font.scale", ConfigType.DOUBLE, 1.0d, 0.5d, 2.0d, Set.of(ConfigScope.GLOBAL), false, true, ui, "rts.settings.ui.fontScale"),
                new ConfigOption("rts.core.module.workers", ConfigType.INT, 2, 1, 8, Set.of(ConfigScope.GLOBAL), false, false, core, "rts.settings.workers"),
                new ConfigOption("rts.ui.theme.mode", ConfigType.STRING, "dark", null, null, Set.of(ConfigScope.GLOBAL), false, false, ui, "rts.settings.theme.mode"),
                new ConfigOption("rts.ai.token", ConfigType.SECRET, "", null, null, Set.of(ConfigScope.GLOBAL), true, true, ai, "rts.settings.ai.token"));
        return new ConfigSchema() { public ModuleId owner() { return core; } public int version() { return 1; } public List<ConfigOption> options() { return options; } };
    }
    @Test void secretRowIsAlwaysMaskedAndNeverLeaksSnapshotRawValue() {
        FakeConfig fake = new FakeConfig(); ConfigEditorModel model = new ConfigEditorModel(fake, List.of(schema()));
        ConfigRow secret = model.row("rts.ai.token");
        assertEquals(ConfigType.SECRET, secret.type()); assertEquals("***", secret.value()); assertTrue(secret.secretConfigured());
        assertTrue(model.rows().stream().noneMatch(r -> String.valueOf(r.value()).contains(RAW_SECRET)));
        assertFalse(model.rows().toString().contains(RAW_SECRET));
    }
    @Test void stagedEditsValidateRangeAndTypeKeepingPreviousValueAndErrors() {
        FakeConfig fake = new FakeConfig(); ConfigEditorModel model = new ConfigEditorModel(fake, List.of(schema()));
        assertFalse(model.dirty()); assertFalse(model.restartRequired()); assertEquals(2, model.row("rts.core.module.workers").value());
        var ok = model.edit("rts.core.module.workers", "4"); assertTrue(ok.valid()); assertTrue(model.dirty()); assertEquals(4, model.row("rts.core.module.workers").value());
        var tooHigh = model.edit("rts.core.module.workers", "99"); assertFalse(tooHigh.valid()); assertEquals("RTS-UI-003", tooHigh.code()); assertEquals("rts.ui.settings.error.range", tooHigh.messageKey());
        assertEquals(4, model.row("rts.core.module.workers").value()); assertEquals("rts.ui.settings.error.range", model.row("rts.core.module.workers").error()); assertThrows(IllegalStateException.class, () -> model.commandFor("rts.core.module.workers", "r-1"));
        assertFalse(model.edit("rts.core.module.workers", "not-a-number").valid()); assertEquals(4, model.row("rts.core.module.workers").value());
        assertTrue(model.edit("rts.core.module.workers", "7").valid()); assertEquals("", model.row("rts.core.module.workers").error());
        var cmd = model.commandFor("rts.core.module.workers", "r-2"); assertEquals("rts.settings.set", cmd.type()); assertEquals("rts.core.module.workers", cmd.args().get("key")); assertEquals("7", cmd.args().get("value"));
        assertFalse(model.edit("rts.ui.font.scale", "NaN").valid()); assertFalse(model.edit("rts.ui.font.scale", "0.25").valid()); assertTrue(model.edit("rts.ui.font.scale", "1.5").valid()); assertTrue(model.restartRequired());
        assertFalse(model.edit("rts.core.module.demo.enabled", "maybe").valid()); assertTrue(model.edit("rts.core.module.demo.enabled", "false").valid()); assertEquals(false, model.row("rts.core.module.demo.enabled").value());
        assertFalse(model.edit("rts.not.in.schema", "x").valid()); assertFalse(model.edit("rts.ai.token", "replacement").valid());
        assertEquals("***", model.row("rts.ai.token").value()); assertEquals(0, fake.writes); assertEquals(0, fake.reloads);
    }
    @Test void secretReplacementIsOnlyOpaqueCommandAndNeverStagedOrDisplayed() {
        FakeConfig fake = new FakeConfig(); ConfigEditorModel model = new ConfigEditorModel(fake, List.of(schema()));
        var cmd = model.secretCommand("rts.ai.token", "synthetic-new-secret-value", "req-secret");
        assertEquals("rts.settings.set", cmd.type()); assertEquals("rts.ai.token", cmd.args().get("key")); assertEquals("true", cmd.args().get("secret"));
        assertEquals("***", model.row("rts.ai.token").value()); assertFalse(model.dirty()); assertFalse(model.rows().toString().contains("synthetic-new-secret-value"));
        assertThrows(IllegalArgumentException.class, () -> model.secretCommand("rts.ui.theme.mode", "x", "r"));
        assertSections(model);
        assertEquals(0, fake.writes); assertEquals(0, fake.reloads);
    }
    private static void assertSections(ConfigEditorModel model) { var sections = model.sections(); assertFalse(sections.isEmpty()); assertTrue(sections.stream().flatMap(s -> s.rows().stream()).count() == 5); assertTrue(sections.stream().allMatch(s -> s.labelKey().equals("rts.ui.settings.section"))); }
}
