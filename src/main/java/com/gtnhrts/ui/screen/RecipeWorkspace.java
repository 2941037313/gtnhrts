package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import net.minecraft.client.gui.GuiScreen;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** A selected order owns both the graph and the bill of materials, including error previews. */
final class RecipeWorkspace {
    record View(QueueEntry order, ProductionPlan plan, boolean pending, boolean stalePlan, boolean locked,
                boolean diagnostic, boolean missingOnly, boolean showSummary, int count, boolean manual, boolean graph,
                Set<String> collapsed, boolean busy) {}
    private record BatchChange(QueueEntry entry, int original, int next, long updateAt) {}
    private final LiquidCommanderScreen host;
    private final NeiPlanExport export = new NeiPlanExport();
    private boolean showSummary;
    private final Set<String> hiddenGroups = new java.util.HashSet<>();
    private final WheelHint batchHint = new WheelHint();
    private BatchChange batch;
    private QueueEntry batchFocus;

    void blurBatches() { batchFocus = null; }
    private View current;

    RecipeWorkspace(LiquidCommanderScreen host) { this.host = host; }

    static boolean hasTree(ProductionPlan plan) {
        return plan != null && plan.rootTree != null;
    }

    /** 保存样板或改配方重算期间，仅对同一订单保留上一帧只读树以避免空白页闪烁；不写回订单计划，也不允许执行旧计划。 */
    static ProductionPlan resolveDisplayPlan(QueueEntry row, ProductionPlan draft, ProductionPlan livePlan,
                                             boolean previewPending, QueueEntry previousOrder, ProductionPlan previousPlan) {
        if (hasTree(draft)) return draft;
        if (hasTree(livePlan)) return livePlan;
        if (previewPending && row != null && previousOrder == row && hasTree(previousPlan)
                && row.target != null && row.target.equals(previousPlan.target)) {
            return previousPlan;
        }
        return livePlan;
    }

    View view(boolean missingOnly, boolean graph, Set<String> collapsed) {
        var q = ProductionQueue.get();
        var cr = CraftingUiApi.get();
        boolean previewPending = cr.isPreviewPending();
        var row = q.getSelectedEntry();
        var issue = q.getLastDiagnosticEntry();
        boolean diagnostic = issue != null
                && (hasTree(issue.getLastPlan())
                || (previewPending && current != null && current.order == issue && hasTree(current.plan)))
                && (row == null || row.entryId.equals(issue.entryId)) && !q.requiresPatterns();
        if (diagnostic) row = issue;
        var draft = cr.previewTree(row);
        ProductionPlan livePlan = row == null ? null : row.getLastPlan();
        if (row != null && TaskManager.get().isExecutingEntry(row) && TaskManager.get().getActiveJob() != null)
            livePlan = TaskManager.get().getActiveJob().getPlan();
        var plan = resolveDisplayPlan(row, draft, livePlan, previewPending,
                current == null ? null : current.order, current == null ? null : current.plan);
        boolean stalePlan = plan != null && plan != draft && plan != livePlan;
        if (current != null && (current.graph != graph || current.order != row)) {
            showSummary = false;
            blurBatches();
        }
        if (current != null && current.order != row) { batch = null; focusOnDraw = null; hiddenGroups.clear(); }
        current = new View(row, plan, previewPending || draft != null, stalePlan,
                row == null || row.isToolUpgrade() || TaskManager.get().isQuantityLocked(row),
                diagnostic, missingOnly, showSummary, row == null ? 0 : row.getCount(), q.requiresPatterns(),
                graph, graph ? Set.of() : Set.copyOf(collapsed), TaskManager.get().terminalBusy());
        return current;
    }

    void tick() {
        export.tick();
        if (batch != null && System.nanoTime() >= batch.updateAt) commit();
    }

    void close() {
        export.cancel();
        blurBatches();
        batch = null;
        current = null;
    }

    void commit() {
        BatchChange edit = batch;
        batch = null;
        var q = ProductionQueue.get();
        if (edit == null || edit.entry != q.getSelectedEntry() || edit.entry.getCount() != edit.original
                || TaskManager.get().isQuantityLocked(edit.entry) || edit.entry.isToolUpgrade()) return;
        int index = q.indexOfEntryId(edit.entry.entryId);
        if (index < 0 || edit.original == edit.next) return;
        CraftingUiApi.get().adjustQueueCount(index, edit.next - edit.original);
        CraftingUiApi.get().requestQueuePreview();
        host.refreshView();
    }

    private void adjust(View v, OrderMaterials.Hint hint, int direction) {
        if (v != current && !v.equals(current) || v.locked || v.diagnostic || v.pending || hint == null) return;
        int count = batch == null ? v.count : batch.next;
        int max = QueueEntry.maxAllowedCount(v.order.target);
        int next = direction == 0 ? hint.produced() : OrderMaterials.stepBatches(count, direction,
                GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), hint.perBatch(), max);
        if (next <= 0 || next > max) return;
        batch = new BatchChange(v.order, v.count, next, System.nanoTime() + 180_000_000L);
    }

    private ItemKey focusOnDraw;

    void empty(CommanderWidgets k, View view) {
        var body = k.body;
        k.button(body.top(32).left(120), zhEn("返回队列", "Back to queue"), Icon.CHEVRON_LEFT, Style.TEXT, null,
                () -> host.openCraftingSubTab("queue"));
        var center = body.below(37);
        String title = view.order == null ? zhEn("还没有合成任务", "No crafting tasks")
                : view.pending ? zhEn("正在检查材料和机器…", "Checking materials and machines…")
                : view.plan != null && !view.plan.success ? OrderMaterials.issue(view.plan)
                : zhEn("暂时无法显示合成树", "Recipe tree unavailable");
        k.paint(center.top(center.h() / 2).bottom(42), (w,h,over) -> {
            center(title,0,0,w,h,14,k.colors.muted);
            if (over) k.tooltip(title);
        });
        if (view.order == null || !view.pending) {
            var button = center.bottom(center.h() / 2).top(32);
            k.button(button.inset(Math.max(0, button.w() - 153) / 2,0),
                    view.order == null ? zhEn("选择物品", "Choose an item") : zhEn("重新检查", "Recheck"),
                    Style.OUTLINE, view.order == null ? host::searchForItem : host::replanQueue);
        }
    }

    void focus(ItemKey key) {
        showSummary = false;
        focusOnDraw = key;
        host.refreshView();
    }

    void build(CommanderWidgets k, RecipeTreeCanvas canvas, CommanderWidgets.Content graph,
               Runnable back, Runnable more, Runnable start) {
        var v = current;
        var p = k.colors;
        var b = k.body;
        boolean compact = !v.graph || b.w() < 664;
        var header = b.top(33);
        k.icon(header.left(30), Icon.CHEVRON_LEFT, zhEn("返回队列", "Back to queue"), back);
        k.icon(header.right(30), Icon.MORE, zhEn("配方和显示选项", "Recipe and display options"), more);
        var space = header.after(34).before(36);
        if (start != null && space.w() >= 208) {
            String action = v.diagnostic ? zhEn("重试", "Retry") : v.busy ? zhEn("排到下一项", "Craft next")
                    : v.locked ? zhEn("继续合成", "Resume") : zhEn("开始合成", "Start");
            k.button(space.right(90), action, Style.PRIMARY, start);
            space = space.before(98);
        }
        if (compact) {
            k.icon(space.right(29), showSummary ? Icon.TREE : Icon.MATERIALS,
                    showSummary ? zhEn("返回", "Back") : zhEn("查看用料", "Materials"), () -> {
                        showSummary = !showSummary;
                        host.refreshView();
                    });
            space = space.before(34);
        }
        var hint = OrderMaterials.hint(v.plan);
        if (hint != null && !v.locked && !v.diagnostic && !v.pending) {
            if (space.w() < 386) {
                header = b.below(35).top(29);
                b = b.below(33);
            } else {
                header = space.right(Math.min(264, Math.max(207, space.w() / 2)));
                space = space.before(header.w() + 5);
            }
            batchControls(k, header, v, hint);
        }
        var title = space;
        k.hit(title, (w, h, over) -> {
            int count = batch == null ? v.count : batch.next;
            String name = v.order.target.displayName + "  " + HomeStatus.count(v.order.target, count);
            boolean multiple = ProductionQueue.get().size() > 1;
            strong(name, 2, 0, w - (multiple ? 20 : 3), h, 15, multiple && over ? p.accent : p.ink);
            if (multiple) com.gtnhrts.ui.glass.RtsIcons.draw(Icon.CHEVRON_DOWN, w - 10, h / 2d, 12, p.muted);
            if (over) k.tooltip(name + (multiple ? zhEn(" · 切换任务", " · Select task") : ""));
        }, button -> { if (button == 0 && ProductionQueue.get().size() > 1) host.pickTreeOrder(); });
        var body = b.below(40);
        int panelWidth = compact ? (showSummary ? body.w() : 0) : Math.max(212, Math.min(328, body.w() / 3));
        if (panelWidth > 0) summary(k, body.right(panelWidth), v.plan, host::focusMaterial);
        if (panelWidth == body.w()) return;
        var work = body.before(panelWidth + (compact ? 0 : CommanderBounds.GAP));
        if (!v.graph) {
            host.buildStepList(k, work, v);
            return;
        }
        k.content(work, (x, y, w, h, mx, my) -> {
            graph.draw(x, y, w, h, mx, my);
            if (focusOnDraw != null) {
                canvas.focus(focusOnDraw);
                focusOnDraw = null;
            }
        });
    }

    private void batchControls(CommanderWidgets k, CommanderBounds b, View v, OrderMaterials.Hint hint) {
        var p = k.colors;
        boolean round = hint.remainder(v.count) > 0 && hint.produced() <= QueueEntry.maxAllowedCount(v.order.target);
        int width = round ? Math.min(85, b.w() / 2) : 0;
        var group = b.before(width);
        var value = group.inset(28, 0);
        var control = k.action(value.w(), value.h(), (w,h,over) -> {
            boolean focused = batchFocus == v.order;
            rect(0, 0, w, h, 4, focused ? p.accent : p.border);
            rect(1, 1, w - 2, h - 2, 3, focused || over ? p.hover : p.surface);
            int count = batch == null ? v.count : batch.next;
            var currentHint = OrderMaterials.hint(count, hint.perBatch());
            center(currentHint.batches() + zhEn(" 批", currentHint.batches() == 1 ? " batch" : " batches"), 1, 0, w - 2, h, 12, p.ink);
            if (batchHint.visible(over, System.nanoTime())) k.tooltip(focused
                    ? zhEn("滚轮调 1 批 · Shift 调 16 批 · Ctrl 翻倍或减半", "Scroll 1 batch · Shift 16 · Ctrl double or halve")
                    : zhEn("点击批数后可用滚轮调整", "Click the batch count to enable scrolling"));
        }, mouse -> {
            if (mouse == 0 && v.equals(current)) batchFocus = v.order;
        });
        control.onMouseScrolled((dir, amount) -> {
            if (batchFocus == v.order && !k.ui.isPopupOpen())
                adjust(v, hint, dir == com.cleanroommc.modularui.api.UpOrDown.UP ? 1 : -1);
            return true;
        });
        k.root.child(control.pos(value.x(), value.y()));
        k.icon(group.left(27), Icon.MINUS, zhEn("减少批数", "Fewer batches"), () -> adjust(v, hint, -1));
        k.icon(group.right(27), Icon.PLUS, zhEn("增加批数", "More batches"), () -> adjust(v, hint, 1));
        if (round) k.button(b.right(width), zhEn("补到 ", "Round to ") + hint.produced(), null,
                Style.OUTLINE, zhEn("将合成数量补到整批", "Set the order to the full batch yield"), () -> adjust(v, hint, 0));
    }

    private record SummaryLine(String group, ItemKey item, int amount, boolean alert) {}
    private void add(List<SummaryLine> lines, String name, Map<ItemKey, Integer> values, boolean alert) {
        if (values.isEmpty()) return;
        lines.add(new SummaryLine(name, null, values.size(), alert));
        if (hiddenGroups.contains(name)) return;
        values.forEach((key, value) -> lines.add(new SummaryLine(null, key, value, alert)));
    }

    void summary(CommanderWidgets k, CommanderBounds area, ProductionPlan plan, Consumer<ItemKey> focus) {
        var totals = RecipeTreeSummary.from(plan);
        var p = k.colors;
        k.surface(area);
        var body = area.inset(CommanderBounds.ROW_PAD);
        k.title(body.top(32), zhEn("材料清单", "Materials"));
        var entries = new ArrayList<SummaryLine>();
        add(entries, zhEn("还缺", "Missing"), totals.missing, true);
        add(entries, zhEn("所需原料", "Materials needed"), totals.materials, false);
        add(entries, zhEn("中间产物", "Intermediate products"), totals.intermediates, false);
        add(entries, zhEn("成品", "Output"), totals.products, false);
        var list = body.below(34).above(NeiPlanExport.available() ? 42 : 0);
        k.list("tree_bom", list, entries.size(), i -> {
            var line = entries.get(i);
            var item = line.item;
            int width = list.w() - 8;
            int color = line.alert ? p.trmWarn() : p.ink;
            if (item == null) return k.action(width, 26, (w,h,over) -> {
                rect(0,0,w,1,0,p.trmHairline());
                int ink = over ? p.accent : line.alert ? color : p.muted;
                com.gtnhrts.ui.glass.RtsIcons.draw(hiddenGroups.contains(line.group) ? Icon.CHEVRON_RIGHT
                        : Icon.CHEVRON_DOWN, 9, h / 2d, 14, ink);
                strong(line.group, 21, 0, w - 52, h, 12, ink);
                right(Integer.toString(line.amount),w - 31,0,29,h,11,ink);
            }, mouse -> {
                if (mouse != 0) return;
                if (!hiddenGroups.add(line.group)) hiddenGroups.remove(line.group);
                host.refreshView();
            });
            int pitch = UiDensity.current().line;
            var row = k.action(width, pitch, (w,h,over) -> {
                if (over) rect(0,0,w,h,3,p.hover);
                var amount = OrderMaterials.amount(item, line.amount);
                text(item.displayName, 27, 0, w - 96, h, 12, color);
                right(amount, w - 66, 0, 64, h, 11.5f, color);
                if (over) k.tooltip(item.displayName + " × " + amount);
            }, mouse -> { if (mouse == 0) focus.accept(item); });
            return row.child(display(item, ItemKeyAdapter.toStack(item), 23).pos(1,(pitch - 23) / 2));
        });
        if (!NeiPlanExport.available()) return;
        var exportBox = body.bottom(32);
        boolean missing = !totals.missing.isEmpty();
        boolean recipeOnly = !missing && totals.materials.isEmpty() && !plan.stages.isEmpty();
        if (!missing && totals.materials.isEmpty() && !recipeOnly) return;
        var kind = missing ? NeiPlanExport.Kind.MISSING : recipeOnly ? NeiPlanExport.Kind.RECIPES : NeiPlanExport.Kind.MATERIALS;
        String label = missing ? zhEn("导出缺料到 NEI", "Export missing")
                : recipeOnly ? zhEn("导出配方到 NEI", "Export recipes") : zhEn("导出原料到 NEI", "Export materials");
        k.button(exportBox.before(34), label, Style.OUTLINE, () -> export.start(plan, kind, host::showToast));
        k.icon(exportBox.right(31), Icon.CHEVRON_DOWN, zhEn("选择导出内容", "Export options"), () -> {
            var options = new ArrayList<LiquidWidgets.MenuOption>();
            if (missing) options.add(LiquidWidgets.MenuOption.item(zhEn("缺少的材料", "Missing items"), false,
                    () -> export.start(plan, NeiPlanExport.Kind.MISSING, host::showToast)));
            if (!totals.materials.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("全部原料", "All materials"), false,
                    () -> export.start(plan, NeiPlanExport.Kind.MATERIALS, host::showToast)));
            if (!plan.stages.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("本次使用的配方", "Recipes"), false,
                    () -> export.start(plan, NeiPlanExport.Kind.RECIPES, host::showToast)));
            k.ui.openContextMenu("export_bom", host.pointerX(), host.pointerY(), zhEn("导出到 NEI 书签", "Export to NEI"), options);
        });
    }
}
