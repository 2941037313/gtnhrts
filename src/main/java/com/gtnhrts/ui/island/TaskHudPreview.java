package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.execution.ProductionHud;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.execution.ProductionWork;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.island.MuoniumIslandBridge.RtsSummarySnapshot;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Render the real task panel locally, without publishing a notification or touching the active job. */
public final class TaskHudPreview {
    private final TaskIslandPanel panel = new TaskIslandPanel();
    private final ProductionWork.Contents input = new ProductionWork.Contents(true, List.of(
            new ProductionWork.Material(ItemKey.of("gregtech:gt.integrated_circuit", 1, "Circuit"), 1, false),
            new ProductionWork.Material(ItemKey.of("gregtech:gt.metaitem.01", 11028, zhEn("钛锭", "Titanium Ingot")), 62, false)));
    private final ProductionWork.Contents output = new ProductionWork.Contents(true, List.of(
            new ProductionWork.Material(ItemKey.of("gregtech:gt.metaitem.01", 17028, zhEn("钛板", "Titanium Plate")), 1, false)));
    private final long start = System.currentTimeMillis();
    private RtsSummarySnapshot sample;

    public int height() {
        return (RtsConfig.uiIslandStyle == RtsDynamicIsland.STYLE_COMPACT ? ProductionCard.COMPACT : ProductionCard.HEIGHT)
                + TaskInventory.MAX_HEIGHT + TaskInventory.KEYS + 26;
    }

    public void draw(int w, int h) {
        int width = Math.min(ProductionCard.WIDTH, w - 8);
        long now = System.currentTimeMillis();
        long elapsed = Math.floorMod(now - start + 600, 12000);
        int received = (int) (elapsed / 1200);
        if (sample == null || sample.production.hud().received() != received) {
            var recipe = new ProductionWork.Contents(false, List.of(input.items().get(0),
                    new ProductionWork.Material(input.items().get(1).key(), 1, false)));
            var work = new ProductionWork(1, 0, 1, received, 10, 10, input, output, 1200, 12000,
                    0, now - elapsed % 1200, true, -1, -1, recipe, output, input, false);
            sample = RtsSummarySnapshot.production(new ProductionHud(zhEn("钛板", "Titanium Plate"), received, 10,
                    false, 240 - received * 24L, TaskReport.State.WORKING, zhEn("卷板机", "Bending Machine"),
                    null, zhEn("正在加工", "Processing"), 1, false, 24, true, work), new String[]{"", ""});
        }
        panel.prepare(sample, TaskHudDetails.EMPTY, new IslandLayout.Slot((w - width) / 2, 4, width, h - 8), "", "info");
        panel.draw(sample);
    }
}
