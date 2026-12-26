package com.gtnhrts.ui.core.settings;

import com.gtnhrts.ui.core.control.UiControlRole;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.ui.core.settings.SettingsId.*;
import static com.gtnhrts.ui.core.settings.SettingsSectionId.DISPLAY;
import static com.gtnhrts.ui.core.settings.SettingsUiAction.*;
import static com.gtnhrts.ui.core.settings.SettingsUiReducer.apply;
import static com.gtnhrts.ui.core.settings.SettingsUiTransition.Command;
import static org.junit.jupiter.api.Assertions.*;

final class SettingsUiCatalogTest {
    @Test void newControlsAndLegacyOptionsAppearOnceInTheirOwnSection() {
        var values = new EnumMap<SettingsId, SettingsUiValue>(SettingsId.class);
        for (var id : SettingsId.values()) values.put(id, SettingsUiValue.toggle(false));
        var state = SettingsUiCatalog.create(values, Set.of(DISPLAY), null, null, 5);
        assertEquals(List.of(SettingsSectionId.values()), state.sections.stream().map(it -> it.id).toList());
        var seen = EnumSet.noneOf(SettingsId.class);
        for (var section : state.sections) {
            assertEquals(section.id == DISPLAY, section.expanded);
            assertEquals(Arrays.stream(SettingsId.values()).filter(id -> id.section == section.id).toList(),
                    section.rows.stream().map(row -> row.id).toList());
            for (var row : section.rows) assertTrue(seen.add(row.id), row.id.name());
        }
        assertEquals(values.keySet(), seen);
        assertEquals(5, state.scroll);
        for (var registration : SettingsUiCatalog.registrations()) {
            var control = registration.getValue();
            assertEquals(switch (control.getId().kind) {
                case CHOICE -> UiControlRole.CHOICE;
                case ACTION -> UiControlRole.COMMAND;
                case STEP_VALUE -> UiControlRole.HOLD_REPEAT;
                case SENSITIVITY -> UiControlRole.DRAG;
                default -> UiControlRole.TOGGLE;
            }, control.getRole());
        }
    }

    @Test void sparseSnapshotKeepsDisabledAndUnavailableSettingsInert() {
        var disabled = new SettingsUiValue(false, "", 0, 1, false, "server.locked");
        var state = SettingsUiCatalog.create(Map.of(LAYOUT_LOCK, disabled, DENSITY, SettingsUiValue.toggle(true)),
                null, Set.of(LAYOUT_LOCK), null, 0);
        assertEquals(2, state.section(DISPLAY).rows.size());
        assertEquals("server.locked", state.row(LAYOUT_LOCK).disabledReasonKey);
        assertNull(state.row(UI_SCALE));
        for (var id : List.of(LAYOUT_LOCK, DENSITY, UI_SCALE)) {
            var result = apply(state, setting(Type.TOGGLE_VALUE, id));
            assertEquals(Command.NONE, result.command);
            assertSame(state, result.state);
        }
        var hint = apply(state, setting(Type.TOGGLE_HINT, LAYOUT_LOCK));
        assertTrue(hint.state.row(LAYOUT_LOCK).hintExpanded);
        assertFalse(state.row(LAYOUT_LOCK).hintExpanded);
        assertFalse(hint.state.row(LAYOUT_LOCK).enabled);
    }

    @Test void changingScaleWidthAndLayoutLeavesOtherControlsAndTheSourceSnapshotAlone() {
        var fourSteps = new SettingsUiValue(false, "", 1, 4, true, "");
        var state = SettingsUiCatalog.create(Map.of(UI_SCALE, fourSteps, PANEL_WIDTH, fourSteps,
                LAYOUT_LOCK, SettingsUiValue.toggle(false)), null, null, null, 0);
        var display = apply(state, SettingsUiAction.section(DISPLAY)).state;
        var changed = apply(display, adjust(UI_SCALE, 9)).state;
        changed = apply(changed, sensitivity(PANEL_WIDTH, -0.2)).state;
        changed = apply(changed, setting(Type.TOGGLE_VALUE, LAYOUT_LOCK)).state;
        changed = apply(changed, scroll(91, 60)).state;
        assertTrue(changed.section(DISPLAY).expanded);
        assertEquals(3, changed.row(UI_SCALE).valueIndex);
        assertEquals(0, changed.row(PANEL_WIDTH).valueIndex);
        assertTrue(changed.row(LAYOUT_LOCK).active);
        assertEquals(60, changed.scroll);
        assertEquals(1, state.row(UI_SCALE).valueIndex);
        assertEquals(1, state.row(PANEL_WIDTH).valueIndex);
        assertFalse(state.row(LAYOUT_LOCK).active);
        assertFalse(state.section(DISPLAY).expanded);
    }
}
