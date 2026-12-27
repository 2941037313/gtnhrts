package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.api.ui.UnifiedBindDraft.Context;
import com.gtnhrts.api.ui.UnifiedBindDraft.Mode;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BindingHudTest {
    @Test void machinePickerOpensExactlyTheClickedMachineWithoutSavingOrKeepingInvalidTargets() {
        var machine = new BlockPos3(15, 68, 71);
        var opened = new java.util.ArrayList<BlockPos3>();
        var draft = UnifiedBindDraft.machinePicker(pos -> {
            if (!pos.equals(machine)) return UiActionResult.fail("wrong target");
            opened.add(pos);
            return UiActionResult.ok("");
        });
        assertTrue(draft.openOnPick());
        assertTrue(draft.showMachineOverlay());
        assertEquals(List.of(Mode.SELECT), draft.availableModes());
        assertEquals(3, BindingHud.machinePickHints().size());
        assertTrue(BindingHud.machinePickHints().stream().noneMatch(h -> h.key().equals("Enter")));
        assertFalse(draft.pick(null, null).ok);
        assertFalse(draft.pick(null, machine.up()).ok);
        assertTrue(opened.isEmpty());
        assertTrue(draft.pick(null, machine).ok);
        assertTrue(draft.selectedMachines().isEmpty());
        assertFalse(draft.commit(null).ok);
        assertEquals(List.of(machine), opened);
        var batch = UnifiedBindDraft.select(Context.MACHINES, Mode.SELECT, "", list -> UiActionResult.ok(""));
        assertFalse(batch.openOnPick());
        assertTrue(batch.pick(null, machine).ok);
        assertEquals(List.of(machine), batch.selectedMachines());
    }

    @Test
    void warningsLeaveSelectionStationaryAndClearOfHotbarAndCrosshair() {
        for (int[] frame : new int[][]{{1280, 720, 540}, {1280, 720, 360}, {984, 553, 360},
                {640, 360, 360}, {493, 369, 240}, {344, 330, 240}}) {
            int w = frame[0], h = frame[1], guiHeight = frame[2];
            for (int rows = 1; rows <= 2; rows++) {
                var plain = BindingHud.bounds(w, h, guiHeight, 560, rows, false);
                var error = BindingHud.bounds(w, h, guiHeight, 560, rows, true);
                assertEquals(plain.y(), error.y());
                assertEquals(plain.x(), error.x());
                assertEquals(w / 2, error.cx());
                assertTrue(error.x() >= 10 && error.right() <= w - 10);
                assertTrue(error.y() >= 6 && error.bottom() <= h - 46.0 * h / guiHeight);
                assertTrue(error.bottom() <= h / 2 - 18 || error.y() >= h / 2 + 18);
            }
        }
    }

    @Test
    void keyboardHintsShowOnlyAvailableControls() {
        var single = BindingHud.shortcuts(true, false, true);
        var modes = BindingHud.shortcuts(true, true, false);
        var ports = BindingHud.shortcuts(false, true, false);
        var area = BindingHud.shortcuts(false, false, false);
        assertEquals(4, area.size());
        assertEquals(6, modes.size());
        assertEquals(5, ports.size());
        assertEquals(5, single.size());
        assertFalse(ports.stream().anyMatch(h -> h.key().equals("Tab")));
        assertTrue(single.stream().anyMatch(h -> h.key().equals("Tab")));
        assertNotEquals(single.get(3).action(), area.get(2).action());
        for (var keys : java.util.List.of(single, modes, ports, area)) {
            assertEquals("Esc", keys.get(keys.size() - 1).key());
            assertEquals("Enter", keys.get(keys.size() - 2).key());
            assertTrue(BindingHud.rowWidth(keys, RtsTrueTypeFont.bold(11)) < 600);
        }
    }

    @Test
    void deselectHintOnlyAppearsAfterAPickAndClearsOnUndo() {
        for (var context : List.of(Context.MACHINES, Context.STORAGE)) {
            var draft = UnifiedBindDraft.select(context, Mode.SELECT, "Choose", ignored -> UiActionResult.ok(""));
            String before = BindingHud.hint(draft);
            var pos = new BlockPos3(20, 65, 12);
            draft.pick(null, pos);
            assertNotEquals(before, BindingHud.hint(draft));
            draft.undo();
            assertEquals(before, BindingHud.hint(draft));
            draft.pick(null, pos);
            draft.pick(null, pos);
            assertEquals(before, BindingHud.hint(draft));
        }
    }

    @Test
    void worldAndOverheadDeviceToolsNameTheBlacklistActionInBothLanguages() {
        String previous = RtsI18n.getLanguageOverrideForTest();
        try {
            for (var language : List.of("zh_CN", "en_US")) {
                RtsI18n.setLanguageOverrideForTest(language);
                boolean zh = language.equals("zh_CN");
                assertEquals(zh ? "拉黑" : "Blacklist", Mode.REMOVE.label());
                assertEquals(zh ? "解除拉黑" : "Unblock", Mode.RESTORE.label());
                assertEquals(zh ? "拉黑机器" : "Blacklist machines", RegionAction.REMOVE_MACHINE.label());
                assertEquals(zh ? "机器解除拉黑" : "Unblock machines", RegionAction.RESTORE_MACHINE.label());
                assertEquals(zh ? "拉黑仓储" : "Blacklist storage", RegionAction.REMOVE_STORAGE.label());
                assertEquals(zh ? "仓储解除拉黑" : "Unblock storage", RegionAction.RESTORE_STORAGE.label());
            }
        } finally {
            RtsI18n.setLanguageOverrideForTest(previous);
        }
    }

    @Test
    void actionsFromTheDevicePageCannotSwitchToOtherBindings() {
        for (boolean storage : List.of(true, false)) for (boolean remove : List.of(true, false)) {
            var action = RegionAction.devices(storage, remove);
            for (boolean area : List.of(true, false)) {
                var draft = action.pickDevices(area, ignored -> UiActionResult.ok(""));
                var mode = remove ? Mode.REMOVE : Mode.RESTORE;
                assertEquals(area ? Context.AREAS : storage ? Context.STORAGE : Context.MACHINES, draft.context());
                assertEquals(!storage, draft.showMachineOverlay());
                draft.cycleWheel(120);
                draft.setMode(remove ? Mode.RESTORE : Mode.REMOVE);
                draft.cycleWheel(-120);
                assertEquals(mode, draft.mode());
                assertEquals(List.of(mode), draft.availableModes());
                assertEquals(action.label(), BindingHud.title(draft));
                assertEquals(remove ? Icon.BAN : Icon.RESUME, BindingHud.icon(draft));
            }
        }
    }

    @Test
    void machineAreaKeepsMachineOutlinesWhilePickingAndCommittingCorners() {
        var points = new java.util.ArrayList<BlockPos3>();
        var task = RegionAction.REMOVE_MACHINE.pickDevices(true, selected -> {
            points.addAll(selected);
            return UiActionResult.ok("");
        });
        var a = new BlockPos3(64, 12, 34);
        var b = new BlockPos3(82, 17, 35);
        assertTrue(task.showMachineOverlay());
        assertTrue(task.pick(null, a).ok);
        assertFalse(task.commit(null).ok);
        assertTrue(points.isEmpty());
        assertTrue(task.pick(null, b).ok);
        assertTrue(task.commit(null).ok);
        assertEquals(List.of(a, b), points);
        assertTrue(task.selectedMachines().isEmpty());
    }

    @Test
    void areaSelectionKeepsOnlyItsCurrentActionAndLiveSummary() {
        var task = RegionAction.baseBoundary(ignored -> UiActionResult.ok(""));
        assertEquals(List.of(Mode.SELECT), task.availableModes());
        task.cycleWheel(120);
        task.cycleWheel(-120);
        assertEquals(Mode.SELECT, task.mode());
        String initial = BindingHud.hint(task);
        task.area.setCornerA(20, 25, 30);
        String opposite = BindingHud.hint(task);
        task.area.setCornerB(24, 25, 31);
        assertNotEquals(initial, opposite);
        assertNotEquals(opposite, BindingHud.hint(task));
        assertEquals(RegionAction.baseTitle(), BindingHud.title(task));
        assertEquals(Icon.FIT, BindingHud.icon(task));
        assertTrue(BindingHud.summary(task).contains("5×1×2"));
        assertEquals(Mode.SELECT, task.mode());
    }
}
