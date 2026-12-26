package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.island.MuoniumIslandBridge.RtsSummarySnapshot;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Render the real task panel locally, without publishing a notification or touching the active job. */
public final class TaskHudPreview {
    private final TaskIslandPanel panel = new TaskIslandPanel();
    private final RtsSummarySnapshot sample = new RtsSummarySnapshot(
            zhEn("熔炉 × 8", "Furnace × 8"), zhEn("工作台合成", "Crafting at a workbench"),
            "", "", RtsSummarySnapshot.MODE_CRAFTING, true, .625);
    private final TaskHudDetails details = new TaskHudDetails(
            zhEn("示例任务 · 已完成 5/8", "Sample task · 5/8 completed"), List.of(), null);

    public int height() {
        return (RtsConfig.uiIslandStyle == RtsDynamicIsland.STYLE_COMPACT ? 38 : TaskIslandPanel.MIN_HEIGHT) + 8;
    }

    public void draw(int w, int h) {
        int width = Math.min(324, w - 8);
        panel.prepare(sample, details, new IslandLayout.Slot((w - width) / 2, 4, width, h - 8), "", "info");
        panel.draw(sample);
    }
}
