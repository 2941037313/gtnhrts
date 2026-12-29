package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.*;
import com.rtsforeman.legacy.ui.glass.*;
import com.rtsforeman.legacy.ui.planner.RecipeTreeSummary;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.concurrent.CompletableFuture;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

final class TerminalReview {
    final ItemKey key;
    final int count;
    private CompletableFuture<ProductionPlan> work;
    private List<Line> lines;
    private final ProductionQueue.QueueEntry draft;
    private boolean treeVisible;
    private final Set<String> folded = new HashSet<>();
    private record Line(ItemKey item, int stock, int make, int missing) {}

    TerminalReview(ItemKey key, int count) {
        this.key = key;
        this.count = Math.min(count, ProductionQueue.QueueEntry.maxAllowedCount(key));
        draft = new ProductionQueue.QueueEntry(key, null, this.count);
        refresh();
    }

    void cancel() { work.cancel(false); }

    private void refresh() {
        if (work != null) cancel();
        lines = null;
        treeVisible = false;
        folded.clear();
        work = CraftingUiApi.get().previewTerminalOrder(key, count);
    }

    private static List<Line> materials(ProductionPlan plan) {
        var summary = RecipeTreeSummary.from(plan);
        Set<ItemKey> keys = new LinkedHashSet<>(summary.missing.keySet());
        keys.addAll(summary.materials.keySet());
        keys.addAll(summary.intermediates.keySet());
        List<Line> rows = new ArrayList<>();
        for (ItemKey item : keys) {
            rows.add(new Line(item, plan.initialStockSnapshot.getOrDefault(item, 0),
                    summary.intermediates.getOrDefault(item, 0), summary.missing.getOrDefault(item, 0)));
        }
        return rows;
    }

    private static String quantity(ItemKey key, int amount) {
        if (amount <= 0) return "—";
        return Integer.toString(amount) + (TerminalCatalog.fluid(key) ? " mB" : "");
    }

    void draw(LiquidWidgets ui, LiquidCommanderScreen host, int x, int y, int w, int h, int mx, int my,
              Runnable cancel, Runnable tree, Runnable start) {
        var pal = RtsTheme.resolvedPalette();
        var title = RtsTrueTypeFont.bold(13);
        var font = RtsTrueTypeFont.regular(11.5f);
        var mc = Minecraft.getMinecraft();
        // 先读取完成状态，避免后台恰好在两个判断之间失败，getNow 向渲染线程抛出异常。
        boolean done = work.isDone();
        boolean failed = done && work.isCompletedExceptionally();
        ProductionPlan plan = done && !failed ? work.getNow(null) : null;
        boolean ready = plan != null && plan.success;
        String label = key.displayName + " ×" + quantity(key, count);
        title.draw(title.trim(label, w - 80), x, y + 4, pal.ink);
        ui.icon(x + w - 66, y, 30, RtsIcons.Icon.EDIT, "text",
                zhEn("手选配方 · 新建独立订单", "Pick recipes in a new order"), mx, my, tree);
        ui.icon(x + w - 30, y, 30, RtsIcons.Icon.REFRESH, "text", zhEn("重新核对", "Recheck"), mx, my, this::refresh);
        String status = failed ? zhEn("试算中断，请点刷新重试", "Preview interrupted. Refresh to retry.")
                : plan == null ? zhEn("正在核对材料与机器…", "Checking materials and machines…")
                : !plan.routeStationShortfalls.isEmpty() ? plan.routeStationShortfalls
                : !plan.routeDiagnosticNote.isEmpty() ? plan.routeDiagnosticNote : plan.availabilitySummary();
        font.draw(font.trim(status, w - 36), x, y + 27, ready ? pal.trmOk() : plan == null ? pal.muted : pal.trmWarn());
        if (my >= y + 24 && my < y + 46 && mx >= x && mx < x + w - 32) ui.deferTooltip(status, mx, my);
        boolean hasTree = plan != null && plan.rootTree != null;
        if (treeVisible && hasTree) {
            host.drawReviewTree(draft, plan, folded, x, y + 46, w, h - 86, mx, my);
        } else if (plan != null) {
            if (lines == null) lines = materials(plan);
            int col = Math.min(122, w / 5), left = x + w - 3 * col - 9;
            font.draw(zhEn("材料", "Material"), x + 6, y + 56, pal.muted);
            font.draw(zhEn("库存", "Stock"), left, y + 56, pal.muted);
            font.draw(zhEn("制作", "Make"), left + col, y + 56, pal.muted);
            font.draw(zhEn("缺少", "Missing"), left + col * 2, y + 56, pal.muted);
            int visible = Math.max(1, (h - 114) / 32);
            int scroll = ui.registerScrollRegion("terminal_bill", x, y + 73, w, visible * 32, lines.size(), visible);
            for (int i = scroll; i < Math.min(scroll + visible, lines.size()); i++) {
                Line row = lines.get(i);
                int top = y + 73 + (i - scroll) * 32;
                boolean hover = mx >= x && mx < x + w && my >= top && my < top + 30;
                ui.drawRow(x, top, w - 8, 30, false, hover);
                LiquidWidgets.drawItemStack(mc, mc.fontRenderer, ItemKeyAdapter.toStack(row.item), x + 5, top + 3);
                font.draw(font.trim(row.item.displayName, left - x - 42), x + 34, top + 7, pal.ink);
                int[] values = {row.stock, row.make, row.missing};
                for (int j = 0; j < 3; j++) {
                    font.draw(font.trim(quantity(row.item, values[j]), col - 6), left + j * col, top + 7,
                            values[j] == 0 ? pal.muted : j == 2 ? pal.trmDanger() : j == 1 ? pal.trmAccentText() : pal.ink);
                }
                if (hover) ui.deferTooltip(row.item.displayName, quantity(row.item, row.stock) + " / "
                        + quantity(row.item, row.make) + " / " + quantity(row.item, row.missing), mx, my);
            }
            ui.drawThinScrollBar(x + w - 5, y + 73, visible * 32, scroll, visible, lines.size());
        }
        int bottom = y + h - 32, width = (w - 16) / 3;
        ui.drawIconTextButton(x, bottom, width, 32, null, zhEn("取消", "Cancel"), "ghost", mx, my, cancel, null);
        ui.drawIconTextButton(x + width + 8, bottom, width, 32, treeVisible ? RtsIcons.Icon.LIST : RtsIcons.Icon.TREE,
                treeVisible ? zhEn("材料清单", "Materials") : zhEn("查看合成树", "Recipe tree"),
                hasTree ? "ghost" : "text", mx, my, hasTree ? () -> treeVisible = !treeVisible : null, null);
        ui.drawIconTextButton(x + 2 * width + 16, bottom, width, 32, RtsIcons.Icon.PLAY,
                TaskManager.get().terminalBusy() ? zhEn("排队合成", "Queue") : zhEn("开始合成", "Start"),
                ready ? "primary" : "text", mx, my, ready ? start : null, null);
    }
}
