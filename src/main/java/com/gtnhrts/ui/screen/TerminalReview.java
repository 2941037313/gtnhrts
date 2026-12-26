package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.glass.RtsIcons.Icon;

import java.util.HashSet;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

final class TerminalReview {
    final ItemKey key;
    final int count;
    final String pin;
    private CompletableFuture<ProductionPlan> work;
    private final ProductionQueue.QueueEntry draft;
    private boolean treeVisible;
    private long pinsRevision = ProductionQueue.get().manualPinsRevision();
    private final Set<String> folded = new HashSet<>();
    private record View(TerminalReview review, ProductionPlan plan, boolean finished, boolean tree, boolean busy) {}

    private View view;
    Object prepare() {
        if (pinsRevision != ProductionQueue.get().manualPinsRevision()) refresh();
        // Read the completion flag first. A failed future must never break the render thread.
        boolean done = work.isDone();
        ProductionPlan plan = done && !work.isCompletedExceptionally() ? work.getNow(null) : null;
        return view = new View(this, plan, done, treeVisible, TaskManager.get().terminalBusy());
    }

    TerminalReview(ItemKey key, int count, String pin, ProductionPlan preview) {
        this.pin = pin;
        this.key = key;
        this.count = Math.min(count, ProductionQueue.QueueEntry.maxAllowedCount(key));
        draft = new ProductionQueue.QueueEntry(key, null, this.count, pin);
        if (preview == null) refresh();
        else work = CompletableFuture.completedFuture(preview);
    }

    void cancel() { work.cancel(false); }

    private void refresh() {
        if (work != null) cancel();
        pinsRevision = ProductionQueue.get().manualPinsRevision();
        treeVisible = false;
        folded.clear();
        work = CraftingUiApi.get().previewTerminalOrder(key, count, pin);
    }

    void build(CommanderWidgets k, CommanderBounds panel, LiquidCommanderScreen host, Runnable cancel, Runnable tree, Runnable start) {
        var p = k.colors;
        k.section(panel);
        var b = panel.inset(CommanderBounds.ROW_PAD);
        var v = view;
        var plan = v.plan;
        boolean ready = plan != null && plan.success;
        var title = b.top(32);
        k.title(title.before(72), key.displayName + " × " + OrderMaterials.amount(key, count));
        k.icon(title.before(36).right(32), Icon.EDIT,
                zhEn("加入队列并选择配方", "Add to queue and choose recipes"), tree);
        k.icon(title.right(32), Icon.REFRESH, zhEn("重新检查", "Recheck"), this::refresh);
        String status = plan == null ? v.finished ? zhEn("无法预览，请刷新重试", "Preview unavailable. Refresh to retry.")
                : zhEn("检查中…", "Checking…")
                : ready ? zhEn("材料齐全", "Ready") : OrderMaterials.issue(plan);
        k.paint(b.below(32).top(25), (w,h,over) -> {
            String label = OrderMaterials.recipePolicy() + " · " + status;
            text(label, 0, 0, w, h, 13, ready ? p.trmOk() : v.finished ? p.trmWarn() : p.muted);
            if (over) k.tooltip(label);
        });
        boolean hasTree = plan != null && plan.rootTree != null;
        boolean narrow = b.w() < 440;
        var area = b.below(59).above(narrow ? 80 : 43);
        boolean expanded = v.tree && hasTree;
        var rows = OrderMaterials.rows(plan);
        int materialHeight = 25 + Math.max(rows.size(), 1) * UiDensity.current().line;
        boolean combined = !expanded && hasTree && materialHeight + 144 <= area.h();
        if (!expanded && plan != null) table(k, combined ? area.top(materialHeight) : area, plan, rows);
        if (expanded || combined) {
            var canvas = combined ? area.below(materialHeight + CommanderBounds.GAP) : area;
            k.content(canvas, (x,y,w,h,mx,my) -> host.drawReviewTree(draft, plan, folded, combined, x, y, w, h, mx, my));
        }
        var actions = narrow ? b.bottom(72).top(34) : b.bottom(34);
        k.button(actions.cell(0, narrow ? 2 : 3, 6), zhEn("取消", "Cancel"), Style.TEXT, cancel);
        k.button(actions.cell(1, narrow ? 2 : 3, 6), v.tree ? zhEn("材料清单", "Materials")
                        : combined ? zhEn("展开合成树", "Expand tree") : zhEn("查看合成树", "Recipe tree"),
                v.tree ? Icon.MATERIALS : Icon.TREE, Style.OUTLINE, null, hasTree ? () -> treeVisible = !v.tree : null);
        k.button(narrow ? b.bottom(34) : actions.cell(2, 3, 6), v.busy ? zhEn("排入队列末尾", "Add to end of queue") : zhEn("立即开始合成", "Start crafting now"),
                v.busy ? Icon.QUEUE_ADD : Icon.PLAY, Style.PRIMARY, null, ready ? () -> {
                    if (v.busy == TaskManager.get().terminalBusy() && view.equals(v)) start.run();
                } : null);
    }

    private static void table(CommanderWidgets k, CommanderBounds table, ProductionPlan plan, java.util.List<OrderMaterials.Line> rows) {
        var p = k.colors;
        if (rows.isEmpty()) {
            if (plan.success) k.paint(table, (w,h,over) -> center(zhEn("无需额外材料", "No extra materials"),
                    0,0,w,h,13,p.muted));
            return;
        }
        String[] columns = {zhEn("需要", "Need"), zhEn("可用", "Have"),
                zhEn("合成", "Make"), zhEn("还缺", "Short")};
        int col = Math.min(108, (table.w() - 9) / 6);
        int listHeight = UiDensity.current().line;
        k.paint(table.top(24).before(9), (w,h,over) -> {
            text(zhEn("材料", "Material"), 4, 0, w - 4 * col, h, 12, p.muted);
            for (int i = 0; i < columns.length; i++)
                right(columns[i], w - (4 - i) * col, 0, col - 5, h, 12, p.muted);
        });
        k.virtualList("terminal_bill", table.below(25), rows.size(), listHeight, i -> rows.get(i).key(),
                (index,w,h,hover) -> {
                    var row = rows.get(index);
                    var item = row.key();
                    if (hover) rect(0, 1, w, h - 2, 4, p.hover);
                    rect(0, h - 1, w, 1, 0, p.trmHairline());
                    text(item.displayName, h, 0, w - 4 * col - h, h, 12, row.missing() > 0 ? p.trmWarn() : p.ink);
                    int[] amounts = {row.needed(), row.available(), row.making(), row.missing()};
                    var caption = hover ? new StringJoiner("   ") : null;
                    for (int i = 0; i < amounts.length; i++) {
                        int value = amounts[i];
                        String label = value > 0 || i == 1 ? OrderMaterials.amount(item, value) : "—";
                        int color = value <= 0 ? p.muted : i == 3 ? p.trmDanger() : i == 2 ? p.accent : p.ink;
                        right(label, w - (4 - i) * col, 0, col - 5, h, 12, color);
                        if (hover && value > 0) caption.add(columns[i] + " " + label);
                    }
                    if (hover) k.ui.deferTooltip(item.displayName, caption.toString(),
                            k.root.getContext().getAbsMouseX(), k.root.getContext().getAbsMouseY());
                }, null);
    }
}
