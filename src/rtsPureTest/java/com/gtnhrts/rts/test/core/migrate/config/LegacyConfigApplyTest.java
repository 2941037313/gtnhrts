package com.gtnhrts.rts.test.core.migrate.config;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.migrate.config.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LegacyConfigApplyTest {
    @Test
    void existingR2UserValueIsPreservedAsConflictAndExplicitValuesApplyThenRollback() {
        var h = new LegacyConfigDryRunTest.Harness();
        assertTrue(h.config.set("rts.ui.theme.mode", "light").accepted());
        LegacyConfigReport conflictPlan = h.mapper.plan("conflict", 30, List.of(
                new LegacyConfigValue("ui.uiThemeId", "system", "legacy-cfg")));
        assertEquals(1, conflictPlan.count(LegacyConfigReport.Status.CONFLICT));
        LegacyConfigReport.Entry conflict = conflictPlan.withStatus(LegacyConfigReport.Status.CONFLICT).get(0);
        assertEquals("system", conflict.value());
        assertEquals("target-user-value-preserved", conflict.reason());
        Map<String, String> cfgBefore = Map.copyOf(h.ops.files());
        LegacyConfigReport conflictApplied = h.mapper.apply(conflictPlan, true);
        assertEquals(1, conflictApplied.count(LegacyConfigReport.Status.CONFLICT));
        assertEquals("light", h.config.value("rts.ui.theme.mode", String.class));
        assertEquals(cfgBefore, h.ops.files());

        var fresh = new LegacyConfigDryRunTest.Harness();
        LegacyConfigReport plan = fresh.mapper.plan("apply-ok", 31, List.of(
                new LegacyConfigValue("ai.aiModel", "custom-model", "gtnhrts.cfg"),
                new LegacyConfigValue("ai.aiLocalServerPort", "26000", "gtnhrts.cfg"),
                new LegacyConfigValue("ui.uiGlassTintStrength", "0.5", "gtnhrts.cfg"),
                new LegacyConfigValue("rendering.enableUiAnimations", "false", "rts-building.cfg"),
                new LegacyConfigValue("rendering.useBlockGhostPreview", "true", "rts-building.cfg"),
                new LegacyConfigValue("ai.aiApiEnabled", "true", "gtnhrts.cfg")));
        assertEquals(5, plan.count(LegacyConfigReport.Status.MIGRATE));
        assertEquals(1, plan.count(LegacyConfigReport.Status.SKIPPED_DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> fresh.mapper.apply(plan, false));
        assertTrue(fresh.ops.files().isEmpty());
        LegacyConfigReport applied = fresh.mapper.apply(plan, true);
        assertEquals(5, applied.count(LegacyConfigReport.Status.APPLIED));
        assertTrue(applied.applied());
        assertEquals("custom-model", fresh.config.value("rts.ai.core.model", String.class));
        assertEquals(26000, fresh.config.value("rts.ai.core.port", Integer.class));
        assertEquals(0.5, fresh.config.value("rts.ui.glass.tintStrength", Double.class));
        assertEquals(Boolean.FALSE, fresh.config.value("rts.ui.animation.enabled", Boolean.class));
        assertEquals(Boolean.TRUE, fresh.config.value("rts.architect.visual.blockGhostPreview", Boolean.class));
        assertEquals(Boolean.FALSE, fresh.config.value("rts.ai.core.enabled", Boolean.class), "old default enabled must not carry over as true");
        String cfg = fresh.ops.files().get("config/gtnhrts-r2.cfg");
        assertNotNull(cfg);
        assertTrue(cfg.contains("custom-model"));
        assertFalse(cfg.contains("rts.ai.token"));
        assertThrows(IllegalStateException.class, () -> fresh.mapper.apply(applied, true));
        LegacyConfigReport rolled = fresh.mapper.rollback(applied);
        assertTrue(rolled.rolledBack());
        assertEquals(5, rolled.count(LegacyConfigReport.Status.ROLLED_BACK));
        assertEquals("gpt-4o-mini", fresh.config.value("rts.ai.core.model", String.class));
        assertEquals(25575, fresh.config.value("rts.ai.core.port", Integer.class));
        assertEquals(0.12, fresh.config.value("rts.ui.glass.tintStrength", Double.class));
        assertEquals(Boolean.TRUE, fresh.config.value("rts.ui.animation.enabled", Boolean.class));
        assertEquals(Boolean.FALSE, fresh.config.value("rts.architect.visual.blockGhostPreview", Boolean.class));
        assertThrows(IllegalStateException.class, () -> fresh.mapper.rollback(applied));
    }

    @Test
    void uiPreferencesRespectExistingValuesAndConflictingForeignKeybindsThenRollback() {
        LegacyUiStateMapper.MemoryPreferences prefs = new LegacyUiStateMapper.MemoryPreferences();
        prefs.set("rts.ui.page.lastPage", "home");
        LegacyUiStateMapper ui = new LegacyUiStateMapper(prefs, "B"::equals);
        Map<String, String> state = new LinkedHashMap<>();
        state.put("ui.lastPage", "planner");
        state.put("ui.page.planner", "layout");
        state.put("keybind.openTerminal", "G");
        state.put("keybind.priority", "B");
        LegacyConfigReport plan = ui.plan("pref-apply", 32, state);
        assertEquals(2, plan.count(LegacyConfigReport.Status.MIGRATE));
        assertEquals(2, plan.count(LegacyConfigReport.Status.CONFLICT));
        assertTrue(plan.withStatus(LegacyConfigReport.Status.CONFLICT).stream().anyMatch(e -> e.reason().equals("keybind-conflict-other-mod")));
        assertTrue(plan.withStatus(LegacyConfigReport.Status.CONFLICT).stream().anyMatch(e -> e.reason().equals("target-user-value-preserved")));
        assertThrows(IllegalArgumentException.class, () -> ui.apply(plan, false));
        assertNull(prefs.get("rts.keybinds.openTerminal"));
        LegacyConfigReport applied = ui.apply(plan, true);
        assertEquals(2, applied.count(LegacyConfigReport.Status.APPLIED));
        assertEquals("home", prefs.get("rts.ui.page.lastPage"));
        assertEquals("layout", prefs.get("rts.ui.page.planner"));
        assertEquals("G", prefs.get("rts.keybinds.openTerminal"));
        assertNull(prefs.get("rts.keybinds.priority"));
        LegacyConfigReport rolled = ui.rollback(applied);
        assertTrue(rolled.rolledBack());
        assertEquals(2, rolled.count(LegacyConfigReport.Status.ROLLED_BACK));
        assertEquals("home", prefs.get("rts.ui.page.lastPage"));
        assertNull(prefs.get("rts.ui.page.planner"));
        assertNull(prefs.get("rts.keybinds.openTerminal"));
        assertThrows(IllegalStateException.class, () -> ui.rollback(applied));
    }
}
