package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.island.MuoniumIslandBridge.RtsSummarySnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskPanelTextTest {
    @Test void escapeHintKeepsTheCauseAndAddsOnlyDistinctAdvice() {
        var working = new TaskReport(TaskReport.State.WORKING, "Titanium", "Cooling", "", "", "");
        var waiting = new TaskReport(TaskReport.State.HELD, "Titanium", "Cooling", "Missing power", "Restore power", "");
        var repeated = new TaskReport(TaskReport.State.PAUSED, "Titanium", "Cooling", "Paused", "Paused", "");
        assertEquals("Cooling", working.subtitle());
        assertEquals(44, TaskIslandPanel.hintHeight(working));
        assertEquals("Missing power", waiting.subtitle());
        assertEquals(61, TaskIslandPanel.hintHeight(waiting));
        assertEquals(44, TaskIslandPanel.hintHeight(repeated));
    }

    @Test void heldAndFailedHintsUseTheBoundRetryKeyOnlyWhenAvailable() {
        try {
            com.gtnhrts.client.RtsI18n.setLanguageOverrideForTest("zh_CN");
            for (var state : List.of(TaskReport.State.HELD, TaskReport.State.FAILED)) {
                for (boolean active : List.of(true, false)) for (boolean recoverable : List.of(true, false))
                    for (boolean queued : List.of(true, false)) {
                        var action = TaskHudDetails.retryHint(state, active, recoverable, queued, "P", "[O] 主面板");
                        assertTrue(action.contains("[O] 主面板"));
                        assertEquals(active || recoverable || queued, action.contains("[P]"));
                        if (active || recoverable || queued)
                            assertTrue(action.startsWith(state == TaskReport.State.HELD && active ? "[P] 处理后重试" : "[P] 重试"));
                    }
            }
            com.gtnhrts.client.RtsI18n.setLanguageOverrideForTest("en_US");
            assertEquals("[R] Retry   [K] Main panel",
                    TaskHudDetails.retryHint(TaskReport.State.FAILED, false, true, false, "R", "[K] Main panel"));
        } finally {
            com.gtnhrts.client.RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    @Test
    void longFailureDoesNotPushGuidanceOffTheSummaryAndRemainsReadableInFull() {
        String reason = "没有找到有效路径 " + "X".repeat(180) + " 📦";
        var report = new TaskReport(TaskReport.State.HELD, "钢板", "第 2 步", reason, "检查机器正面", "(1,2,3)");
        var pages = TaskPanelText.pages(report, 4, 17, String::length);
        assertTrue(pages.size() > 1);
        assertEquals("检查机器正面", pages.get(0).get(2).text());
        StringBuilder restored = new StringBuilder();
        for (int page = 1; page < pages.size(); page++) {
            assertTrue(pages.get(page).size() <= 4);
            for (var line : pages.get(page)) {
                assertTrue(line.text().length() <= 17);
                assertFalse(Character.isLowSurrogate(line.text().charAt(0)));
                if (line.field() == TaskPanelText.Field.REASON) restored.append(line.text());
            }
        }
        assertEquals(reason, restored.toString());
    }

    @Test
    void progressHasNoRedundantLinesAndUnknownErrorsGetAnExplanation() {
        var running = new TaskReport(TaskReport.State.WORKING, "Item", "Walking", "Walking", "", "Walking");
        assertEquals(1, TaskPanelText.pages(running, 5, 240, String::length).get(0).size());
        var failed = TaskReport.problem(TaskReport.State.FAILED, "Order", "", null, null);
        assertTrue(failed.alert());
        assertFalse(failed.reason().isBlank());
        assertFalse(failed.advice().isBlank());
    }

    @Test
    void limitedRowsKeepTheCauseAndAdviceBeforeOptionalMachineAndHotkeyDetails() {
        var report = new TaskReport(TaskReport.State.WAITING, "Steel", "#4/6", "No output", "Check bus", "40s");
        var keys = new TaskPanelText.Line(TaskPanelText.Field.KEYS, "[B] Panel");
        var run = new TaskPanelText.Line(TaskPanelText.Field.RUN, "Furnace");
        var pages = TaskPanelText.pages(report, List.of(run, keys), 2, 20, String::length);
        assertEquals(List.of("No output", "Check bus"), pages.get(0).stream().map(TaskPanelText.Line::text).toList());
        assertTrue(pages.stream().flatMap(List::stream).toList().containsAll(List.of(run, keys)));
        assertEquals("No output", TaskPanelText.pages(report, 1, 20, String::length).get(0).get(0).text());
    }

    @Test
    void blockedInspectionKeepsBothRemappedKeysVisibleAndExpandsForTheNextTarget() {
        var panel = new TaskIslandPanel();
        var summary = new MuoniumIslandBridge.RtsSummarySnapshot("自动开箱失败", "Test", "", "",
                MuoniumIslandBridge.RtsSummarySnapshot.MODE_CRAFTING, true, 0);
        var slot = new IslandLayout.Slot(12, 110, 210, 74);
        var info = new TaskHudDetails("[J] 本次跳过 · [X] 拉黑", List.of(),
                new TaskHudDetails.Inspection("箱子", "(1, 2, 3)", "J", "X"));
        assertEquals(74, panel.prepare(summary, info, slot, "notice", "warn"));
        assertFalse(panel.click(40, 160, 0));
        assertTrue(panel.click(40, 160, 1));
        assertEquals(38, panel.prepare(summary, info, slot, "", "info"));
        var other = new TaskHudDetails(info.action(), List.of(),
                new TaskHudDetails.Inspection("箱子", "(1, 2, 4)", "J", "X"));
        assertEquals(74, panel.prepare(summary, other, slot, "", "info"));
        assertEquals(38, panel.prepare(summary, other, new IslandLayout.Slot(12, 110, 210, 50), "", "info"));
    }

    @Test
    void inventoryFitsTheFreeAreaAndFollowsTheActualPlayerSlotOrder() {
        var grid = new TaskInventory();
        for (int i = 0; i < 36; i++) assertEquals((i + 9) % 36, TaskInventory.inventoryIndex(i));
        assertEquals(0, grid.fit(374, 42));
        assertEquals(0, grid.fit(148, 170));
        for (int room = 0; room <= 200; room++) assertTrue(grid.fit(374, room) <= room);
        var panel = new TaskIslandPanel();
        var summary = new MuoniumIslandBridge.RtsSummarySnapshot("Steel", "Smelting", "", "",
                MuoniumIslandBridge.RtsSummarySnapshot.MODE_CRAFTING, true, 0.5);
        var info = new TaskHudDetails("[P] Pause", List.of(new TaskPanelText.Line(TaskPanelText.Field.RUN, "Furnace"),
                new TaskPanelText.Line(TaskPanelText.Field.QUEUE, "Press")));
        var slot = new IslandLayout.Slot(12, 20, 374, 240);
        double base = panel.prepare(summary, info, slot, "", "info");
        double expanded = panel.prepare(summary, info, slot, "", "info", true, "Y");
        assertTrue(expanded >= base + TaskInventory.MIN_HEIGHT);
        assertTrue(expanded <= slot.availableHeight());
        assertTrue(panel.click(367, (int) base + 8, 0));
        assertEquals(1, panel.pageIndex());
        assertTrue(panel.click(311, (int) base + 8, 0));
        assertEquals(0, panel.pageIndex());
        assertTrue(panel.click(200, (int) base + 40, 0));
        assertEquals(0, panel.pageIndex());
        assertTrue(panel.click(370, 35, 0));
        assertEquals(38, panel.prepare(summary, info, slot, "", "info", true, "Y"));
    }

    @Test
    void taskCardUsesItsActualSlotForFoldingPagingAndInlineNotices() {
        var panel = new TaskIslandPanel();
        var summary = new MuoniumIslandBridge.RtsSummarySnapshot("Steel", "Smelting", "", "",
                MuoniumIslandBridge.RtsSummarySnapshot.MODE_CRAFTING, true, 0.5);
        var info = new TaskHudDetails("[P] Pause", List.of(new TaskPanelText.Line(TaskPanelText.Field.RUN, "Furnace")));
        var slot = new IslandLayout.Slot(895, 244, 374, 180);
        double h = panel.prepare(summary, info, slot, "", "info");
        assertEquals(h + 17, panel.prepare(summary, info, slot, "Excluded chest", "warn"));
        assertEquals(h, panel.prepare(summary, info, slot, "Smelting", "info"));
        assertFalse(panel.click(640, 18, 1));
        assertFalse(panel.click(1200, 660, 1));
        assertTrue(panel.click(1250, 260, 0));
        assertEquals(38, panel.prepare(summary, info, slot, "", "info"));
        assertTrue(panel.click(1000, 260, 0));
        var small = new IslandLayout.Slot(12, 110, 210, 74);
        assertEquals(74, panel.prepare(summary, info, small, "Excluded chest", "info"));
        assertFalse(panel.click(1250, 260, 0));
        assertTrue(panel.click(120, 158, 0));
        panel.hide();
        assertFalse(panel.click(120, 158, 0));
    }

    @Test void progressShowsOnlyWhenKnownAndMetricsRunOnlyAtIdle() {
        var task = new RtsSummarySnapshot("job", "step", "", "", RtsSummarySnapshot.MODE_CRAFTING, true, .625);
        assertEquals("63%", TaskIslandPanel.progressLabel(task));
        assertFalse(RtsDynamicIsland.showIdleMetrics(task,true));
        for (int mode : new int[]{RtsSummarySnapshot.MODE_IDLE, RtsSummarySnapshot.MODE_RECENT_NOTICE,
                RtsSummarySnapshot.MODE_QUEUE, RtsSummarySnapshot.MODE_AI}) {
            var status = new RtsSummarySnapshot("", "", "", "", mode, false, 0);
            assertEquals("", TaskIslandPanel.progressLabel(status));
            assertFalse(RtsDynamicIsland.showIdleMetrics(status,false));
            assertEquals(mode == RtsSummarySnapshot.MODE_IDLE, RtsDynamicIsland.showIdleMetrics(status,true));
        }
        var paused = new RtsSummarySnapshot("job", "", "", "", RtsSummarySnapshot.MODE_IDLE, false, true, Double.NaN);
        assertFalse(RtsDynamicIsland.showIdleMetrics(paused,true));
        assertEquals("",TaskIslandPanel.progressLabel(paused));
    }
}
