package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaskPanelTextTest {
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
}
