package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import net.minecraft.client.gui.GuiScreen;

import java.util.ArrayList;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** A selected order owns both the graph and the bill of materials, including error previews. */
final class RecipeWorkspace {
    record View(QueueEntry order, ProductionPlan plan, boolean pending, boolean stalePlan, boolean snapshot, boolean locked,
                boolean diagnostic, boolean missingOnly, boolean draft, int count, boolean manual, boolean busy,
                boolean showSteps, int active, int done, int smaller, int displayedSmaller, boolean showLoading,
                int taskNumber, int taskCount) {
        boolean readOnly() { return pending || stalePlan || snapshot; }
        boolean dimActions() { return snapshot || readOnly() && showLoading; }
    }

    static int displayedSmaller(int result, boolean checking, int previous) {
        return checking || result < 0 ? Math.max(0, previous) : result;
    }

    private record Search(QueueEntry row, long version, ProductionPlan plan, long patterns,
                          PatternTreeDraft.Environment environment,
                          java.util.concurrent.CompletableFuture<ProductionPlan> result) {}
    private Search search;

    void cancelSearch() {
        if (search == null) return;
        search.result.cancel(false);
        search = null;
        host.refreshView();
    }

    private boolean editable(View v) {
        return v != null && !v.readOnly() && !v.locked && v.order != null && !v.order.isToolUpgrade()
                && !TaskManager.get().isQuantityLocked(v.order) && hasTree(v.plan)
                && (v.draft ? host.patternTree.plan() == v.plan && host.patternTree.entry() == v.order
                : v.order.getLastPlan() == v.plan && (ProductionQueue.get().findByEntryId(v.order.entryId) == v.order
                || ProductionQueue.get().getLastDiagnosticEntry() == v.order));
    }

    private void startSearch(View view) {
        if (!view.equals(current) || !editable(view) || batch != null || search != null) {
            host.showToast(zhEn("请等待重算完成", "Wait for the updated plan"));
            return;
        }
        search = new Search(view.order, view.order.editVersion(), view.plan, ProductionQueue.get().manualPinsRevision(),
                PatternTreeDraft.Environment.current(), CraftingUiApi.get().findRecipes(view.order, view.plan));
        host.refreshView();
    }

    private boolean validSearch() {
        return search != null && selection == RecipeTreeSelection.current() && batch == null && editable(current)
                && current.order == search.row && current.plan == search.plan && search.row.editVersion() == search.version
                && ProductionQueue.get().manualPinsRevision() == search.patterns
                && search.environment.equals(PatternTreeDraft.Environment.current());
    }

    private void checkSearch() {
        if (search == null) return;
        if (!validSearch()) {
            cancelSearch();
            return;
        }
        if (!search.result.isDone()) return;
        if (search.result.isCompletedExceptionally()) {
            host.showToast(zhEn("配方复算失败，请重试", "Recipe check failed. Try again."));
        } else {
            var pins = ProductionQueue.get().recipeSearchPins(search.row);
            var choices = ProductionQueue.missingChoices(search.result.join(), pins);
            if (search.row.applyRecommendations(search.version, choices)) {
                host.refreshRoute(current.order, false);
                host.showToast(zhEn("已补齐 " + choices.size() + " 个做法", "Added " + choices.size() + " recipes"));
            } else {
                host.showToast(zhEn("没有可补齐的做法", "No additional recipes found"));
            }
        }
        cancelSearch();
    }

    private void searchButton(CommanderWidgets k, CommanderBounds box, View v) {
        if (search != null) k.icon(box, Icon.CLOSE, zhEn("取消查找", "Cancel search"), this::cancelSearch);
        else k.icon(box, Icon.SEARCH_GLOBAL, zhEn("自动找配方 · 只补齐本单，不保存样板",
                "Find recipes · Fill this order without saving patterns"),
                v.locked || v.order.isToolUpgrade() ? null : guarded(v, () -> startSearch(v)));
    }

    // 短暂重算不切换按钮外观。点击仍须核对这一帧显示的订单和计划。
    Runnable guarded(View view, Runnable action) {
        if (action == null || view.dimActions()) return null;
        long version = view.order.editVersion();
        return () -> {
            boolean changed = batch != null;
            if (changed) commit();
            if (changed || !view.equals(current) || view.readOnly() || view.order.editVersion() != version
                    || view.count != view.order.getCount() || selection != RecipeTreeSelection.current()
                    || (view.draft ? host.patternTree.plan() != view.plan
                    : !view.locked && (view.order.getLastPlan() != view.plan
                    || CraftingUiApi.get().showPreviewLoading(view.plan)))) {
                host.showToast(zhEn("正在重算，请稍后再试", "Updating the plan. Try again shortly."));
                return;
            }
            action.run();
        };
    }

    static boolean showLoading(long since, long now) {
        return since != 0 && now - since >= 250_000_000L;
    }

    private long loadingSince;
    private record BatchChange(QueueEntry entry, int original, int next, long updateAt) {}
    private final LiquidCommanderScreen host;
    private final NeiPlanExport export = new NeiPlanExport();
    private final WheelHint batchHint = new WheelHint();
    private BatchChange batch;
    private LiquidWidgets.TextInput amountInput;
    private LiquidWidgets inputOwner;
    private Boolean stepsExpanded;

    private boolean editingAmount() {
        return amountInput != null && amountInput.id.equals(inputOwner.getFocusedInputId());
    }

    void blurBatches() {
        if (editingAmount()) inputOwner.setFocusedInputId(null);
    }

    boolean scrollAmount(int x, int y, int wheel) {
        if (current == null || !editingAmount() || !amountInput.contains(x, y)) return false;
        adjust(current, wheel);
        return true;
    }

    // 在输入未完成时不能让一次点击按上次的有效数量开工。
    boolean invalidAmountClick(int x, int y) {
        return editingAmount() && !amountInput.contains(x, y) && rejectInvalidAmount();
    }

    private boolean rejectInvalidAmount() {
        if (amountInput == null || current == null || current.order == null) return false;
        var result = readAmount(current.order);
        if (result.valid()) return false;
        host.showToast(LiquidOverlays.quantityError(result.error(), TerminalCatalog.fluid(current.order.target)));
        amountInput.allSelected = true;
        return true;
    }

    private QuantityExpression.Result readAmount(QueueEntry order) {
        return QuantityExpression.evaluate(amountInput.value, QueueEntry.maxAllowedCount(order.target));
    }
    private View current;
    QueueEntry order() { return current == null ? host.patternTree.entry() : current.order; }
    private ProductionPlan shortage;
    private QueueEntry shortageRow;
    private java.util.concurrent.CompletableFuture<Integer> smallerWork;
    private long shortageRevision;

    private void cancelSmaller() {
        if (smallerWork != null) smallerWork.cancel(false);
        smallerWork = null;
        shortage = null;
        shortageRow = null;
    }

    /** -1 正在核对，0 没有能保证完成的成品。试算始终属于当前订单的这次预览。 */
    private int smaller(QueueEntry row, ProductionPlan plan, boolean unavailable) {
        if (unavailable || batch != null || row == null || plan == null || plan.success || plan.rootTree == null
                || plan.targetCount <= 1 || plan.targetCount != row.getCount() || row.isToolUpgrade()) {
            cancelSmaller();
            return 0;
        }
        long revision = ProductionQueue.get().manualPinsRevision();
        if (shortage != plan || shortageRow != row || shortageRevision != revision) {
            cancelSmaller();
            shortage = plan;
            shortageRow = row;
            shortageRevision = revision;
            smallerWork = CraftingUiApi.get().previewSmallerOrder(row, plan);
        }
        if (!smallerWork.isDone()) return -1;
        return smallerWork.isCompletedExceptionally() ? 0 : smallerWork.getNow(0);
    }

    private void startSmaller(View view) {
        if (view.smaller <= 0) {
            host.showToast(zhEn("正在核对可做数量，请稍后再试", "Checking the available quantity. Try again shortly."));
            return;
        }
        if (!view.equals(current) || batch != null || view.smaller >= view.count
                || view.order != shortageRow || view.plan != shortage || view.order.getCount() != view.count
                || shortageRevision != ProductionQueue.get().manualPinsRevision()) return;
        host.submitSmallerOrder(view);
    }
    private RecipeTreeSelection selection = RecipeTreeSelection.current();
    private boolean temporaryDiagnosis;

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

    Object page(boolean missingOnly, Set<String> collapsed) {
        if (selection == RecipeTreeSelection.current() && !temporaryDiagnosis && host.patternTree.entry() == null) {
            var completed = selection.completed(ProductionQueue.get());
            if (completed != null) {
                if (current != null) leave();
                return completed;
            }
        }
        return view(missingOnly, true, collapsed);
    }

    void completed(CommanderWidgets k, ProductionHistory.Row row) {
        var area = k.body;
        k.icon(area.top(34).left(32), Icon.CHEVRON_LEFT, host.backHint(), host::leaveTree);
        k.title(area.top(34).after(38), zhEn("合成任务 · 已完成", "Crafting task · Completed"), Icon.CHECK);
        var card = area.below(Math.max(38, (area.h() - 136) / 2)).top(136);
        var p = k.colors;
        k.root.child(display(row.target(), com.gtnhrts.production.recipe.ItemKeyAdapter.toStack(row.target()), 32)
                .pos(card.x() + (card.w() - 32) / 2, card.y()));
        k.paint(card.below(34).top(62), (w,h,over) -> {
            center(RecipeLabels.name(row.target()) + " " + HomeStatus.count(row.target(), row.count()),
                    0, 0, w, 24, 16, p.ink);
            var method = OrderBoard.historyMethod(row);
            center(zhEn("已完成", "Completed") + (method.isEmpty() ? "" : " · " + method),
                    0, 26, w, 22, 13, p.trmOk());
        });
        var actions = card.bottom(32).inset(Math.max(0, card.w() - 286) / 2, 0);
        k.button(actions.cell(0, 2, 8), host.backHint(), Style.OUTLINE, host::leaveTree);
        k.button(actions.cell(1, 2, 8), zhEn("预览下一单", "Preview again"), Style.PRIMARY,
                () -> host.openPatternTree(row.draft()));
    }

    View view(boolean missingOnly, boolean graph, Set<String> collapsed) {
        var q = ProductionQueue.get();
        var row = resolveOrder(q);
        boolean draft = row != null && row == host.patternTree.entry();
        boolean pending;
        boolean diagnostic = false;
        boolean snapshot = false;
        ProductionPlan preview = null;
        ProductionPlan live;
        if (draft) {
            // Drafts opened from patterns or a preview never select or edit a queue row.
            live = host.patternTree.displayPlan();
            pending = live == null && host.patternTree.pending();
        } else {
            var tasks = TaskManager.get();
            var job = tasks.jobFor(row);
            if (row != null && job != null && tasks.isExecutingEntry(row) && (row.target.equals(job.getPlan().target)
                    || row.displayTarget().equals(job.getPlan().target))) {
                // A background check of other queue entries must never replace the executing plan or its clock.
                pending = false;
                live = job.getPlan();
            } else {
                var cr = CraftingUiApi.get();
                pending = cr.isPreviewPending();
                var issue = q.getLastDiagnosticEntry();
                diagnostic = issue != null && (hasTree(issue.getLastPlan())
                        || pending && current != null && current.order == issue && hasTree(current.plan))
                        && (row == null || row.entryId.equals(issue.entryId)) && !q.requiresPatterns();
                if (diagnostic) row = issue;
                preview = cr.previewTree(row);
                snapshot = preview != null && cr.showingPreviousSnapshot();
                live = row == null ? null : row.getLastPlan();
                // Automatic queue checks are silent when this order already has a published tree.
                pending = !snapshot && !tasks.keepExecutionTree(row)
                        && (preview != null && preview != live || cr.showPreviewLoading(live));
            }
        }
        var plan = resolveDisplayPlan(row, preview, live, pending,
                current == null ? null : current.order, current == null ? null : current.plan);
        boolean stalePlan = plan != null && (plan != preview && plan != live || draft && host.patternTree.plan() != plan);
        if (current != null && current.order != row) {
            blurBatches();
            batch = null;
            focusOnDraw = null;
            stepsExpanded = null;
            findMode = false;
        }
        boolean liveSteps = plan != null && !plan.stages.isEmpty() && OrderTiming.live(plan);
        boolean showSteps = stepsExpanded == null ? liveSteps : stepsExpanded;
        var time = liveSteps && showSteps ? OrderTiming.timeline(plan) : null;
        boolean locked = row == null || !draft && (row.isToolUpgrade() || TaskManager.get().isQuantityLocked(row));
        boolean sameOrder = current != null && current.order == row;
        boolean checking = pending || stalePlan || batch != null;
        int result = smaller(row, plan, locked || checking || preview != null);
        int previous = sameOrder && !locked && hasTree(plan) ? current.displayedSmaller : 0;
        if (!pending && !stalePlan) loadingSince = 0;
        else if (!sameOrder || loadingSince == 0) loadingSince = System.nanoTime();
        boolean loading = showLoading(loadingSince, System.nanoTime());
        // Keep the position in the view key so reordering also refreshes the arrow buttons.
        int number = row != null && formalOrder() ? q.indexOfEntryId(row.entryId) + 1 : 0;
        current = new View(row, plan, pending, stalePlan, snapshot, locked,
                diagnostic, missingOnly, draft, row == null ? 0 : row.getCount(), q.requiresPatterns(),
                draft ? TaskManager.get().willQueueEntryWait() : TaskManager.get().terminalBusy(),
                showSteps, time == null ? -1 : time.activeCount(), time == null ? -1 : time.doneCount(),
                Math.max(0, result), displayedSmaller(result, checking, previous), loading, number, number > 0 ? q.size() : 0);
        return current;
    }

    // Explicit choices replace the remembered tree. An automatic shortage report is temporary.
    void openDraft(QueueEntry row) {
        leave();
        selection.remember(row, false);
        host.patternTree.open(row);
    }

    void selectOrder(QueueEntry row) {
        leave();
        selection.remember(row, true);
    }

    void selectCompleted(ProductionHistory.Row row) {
        leave();
        selection.rememberCompleted(row);
    }

    boolean taskPage() {
        return formalOrder() || selection == RecipeTreeSelection.current() && !temporaryDiagnosis
                && host.patternTree.entry() == null && selection.completed(ProductionQueue.get()) != null;
    }

    boolean formalOrder() {
        return selection == RecipeTreeSelection.current() && !temporaryDiagnosis && host.patternTree.entry() == null
                && selection.liveOrder(ProductionQueue.get()) != null;
    }

    boolean switchOrder(int direction) {
        if (!formalOrder()) return false;
        var queue = ProductionQueue.get();
        var next = selection.neighbour(queue, direction);
        if (next == null) return false;
        commit();
        queue.setSelectedIndex(queue.indexOfEntryId(next.entryId));
        host.openSelectedOrderTree();
        return true;
    }

    private void taskBadge(CommanderWidgets k, CommanderBounds box, View v) {
        var p = k.colors;
        if (v.taskNumber == 0) {
            String label = v.diagnostic ? zhEn("检查结果", "Check") : zhEn("临时预览", "Preview");
            k.paint(box, (w,h,over) -> {
                rect(0, (h - 22) / 2, w, 22, 6, p.trmWarnSoft());
                center(label, 2, 0, w - 4, h, 11, p.trmWarn());
                if (over) k.tooltip(v.diagnostic ? zhEn("当前显示上次检查的结果", "Last check result")
                        : zhEn("尚未加入任务列表 · 预览别的物品会替换此页\n点「开始」或「加入列表」保留这单",
                        "Preview only. Opening another preview replaces this one.\nStart or add to tasks to keep it."));
            });
            return;
        }
        boolean single = v.taskCount == 1;
        String help = single ? zhEn("目前只有一项任务，添加下一项后可用 ↑ ↓ 切换\n点击编号返回任务列表",
                "Add another task to switch with ↑ ↓\nClick the number for the task list") : zhEn("按 ↑ ↓ 切换任务 · 点击返回任务列表",
                "Press ↑ ↓ to switch tasks · Click for task list");
        String number = v.taskNumber + "/" + v.taskCount;
        int arrow = box.w() < 80 ? 17 : 24;
        k.hit(box.inset(arrow, 0), (w,h,over) -> {
            rect(0, (h - 22) / 2, w, 22, 6, over ? p.hover : p.accentSoft());
            String name = zhEn("任务 ", "Task ") + number;
            center(com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(11).width(name) <= w - 4 ? name : number,
                    2, 0, w - 4, h, 11, p.trmAccentText());
            if (over) k.tooltip(name + "\n" + help);
        }, button -> {
            if (button == 0) {
                host.queueBoard().revealSelectedOrder();
                host.focusQueue();
            }
        });
        k.icon(box.left(arrow), Icon.CHEVRON_UP, single ? help : zhEn("上一项任务 ↑", "Previous task ↑"),
                v.taskNumber > 1 ? () -> switchOrder(-1) : null);
        k.icon(box.right(arrow), Icon.CHEVRON_DOWN, single ? help : zhEn("下一项任务 ↓", "Next task ↓"),
                v.taskNumber < v.taskCount ? () -> switchOrder(1) : null);
    }

    void diagnose() {
        leave();
        temporaryDiagnosis = true;
    }

    private QueueEntry resolveOrder(ProductionQueue queue) {
        if (selection != RecipeTreeSelection.current()) leave();
        if (temporaryDiagnosis) {
            if (queue.getLastDiagnosticEntry() != null) return queue.getLastDiagnosticEntry();
            temporaryDiagnosis = false;
        }
        if (host.patternTree.entry() != null) return host.patternTree.entry();
        var order = selection.liveOrder(queue);
        if (order != null) return order;
        var draft = selection.draft(queue);
        if (draft != null) {
            host.patternTree.open(draft);
            return draft;
        }
        var initial = queue.getSelectedEntry();
        if (initial != null && initial != queue.getLastDiagnosticEntry()) selection.remember(initial, true);
        return initial;
    }

    void leave() {
        cancelSearch();
        if (selection == RecipeTreeSelection.current()) {
            commit(true);
            if (!temporaryDiagnosis) {
                var draft = host.patternTree.entry();
                if (draft != null) selection.remember(draft, false);
                else if (current != null && current.order != null && !current.diagnostic)
                    selection.remember(current.order, true);
            }
        } else {
            host.clearParents();
            selection = RecipeTreeSelection.current();
        }
        cancelSmaller();
        host.patternTree.clear();
        temporaryDiagnosis = false;
        blurBatches();
        batch = null;
        current = null;
        findMode = false;
        stepsExpanded = null;
        focusOnDraw = null;
    }

    void tick() {
        export.tick();
        checkSearch();
        if (batch != null && System.nanoTime() >= batch.updateAt) commit();
    }

    void close() {
        export.cancel();
        leave();
    }

    void commit() {
        commit(false);
    }

    private void commit(boolean leaving) {
        BatchChange edit = batch;
        batch = null;
        var q = ProductionQueue.get();
        if (selection != RecipeTreeSelection.current() || edit == null || edit.entry.getCount() != edit.original
                || edit.original == edit.next) return;
        if (edit.entry == host.patternTree.entry()) {
            // Commit a last click even inside the debounce interval, but do not launch a preview we will discard.
            if (leaving) edit.entry.setCount(edit.next);
            else host.patternTree.count(edit.next);
            return;
        }
        if (q.findByEntryId(edit.entry.entryId) != edit.entry || TaskManager.get().isQuantityLocked(edit.entry)
                || edit.entry.isToolUpgrade()) return;
        int index = q.indexOfEntryId(edit.entry.entryId);
        if (index < 0) return;
        CraftingUiApi.get().adjustQueueCount(index, edit.next - edit.original);
        CraftingUiApi.get().requestQueuePreview();
        host.refreshView();
    }

    private void adjust(View v, int direction) {
        if (!v.equals(current) || v.locked || v.diagnostic || direction == 0) return;
        int count = batch == null ? v.count : batch.next;
        boolean fluid = TerminalCatalog.fluid(v.order.target);
        int delta = LiquidOverlays.QuantityMath.adjustment(count, Integer.signum(direction),
                GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), fluid);
        int max = QueueEntry.maxAllowedCount(v.order.target);
        int next = Math.max(1, Math.min(max, count + delta));
        setAmount(v, next);
    }

    private void setAmount(View v, int next) {
        if (!v.equals(current) || v.locked || v.diagnostic) return;
        if (amountInput != null) {
            amountInput.value = Integer.toString(next);
            amountInput.syncCaret();
            amountInput.allSelected = editingAmount();
        }
        scheduleAmount(v, next);
    }

    void scheduleAmount(View v, int next) {
        cancelSearch();
        batch = next == v.count ? null : new BatchChange(v.order, v.count, next, System.nanoTime() + 180_000_000L);
    }

    private ItemKey focusOnDraw;

    void empty(CommanderWidgets k, View view) {
        var body = k.body;
        if (view.order != null) taskBadge(k, body.top(33).after(34).left(view.taskNumber > 0 ? 128 : 68), view);
        k.icon(body.top(33).left(30), Icon.CHEVRON_LEFT, host.backHint(), host::leaveTree);
        var center = body.below(24);
        String title = view.order == null ? zhEn("还没有打开合成树", "No crafting tree open")
                : view.pending && !view.showLoading ? ""
                : ServerUtilitiesClaims.checkingStations() && !ServerUtilitiesClaims.workspaceStatus().isEmpty()
                        ? ServerUtilitiesClaims.workspaceStatus()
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
                    view.order == null ? zhEn("去样板选择", "Choose a pattern") : zhEn("重新检查", "Recheck"),
                    Style.OUTLINE, view.draft ? host.patternTree::refresh : view.order == null ? host::findPattern : host::replanQueue);
        }
    }

    void focus(ItemKey key) {
        focusOnDraw = key;
        host.refreshView();
    }

    void build(CommanderWidgets k, RecipeTreeCanvas canvas, Set<String> collapsed, CommanderWidgets.Content graph,
               Runnable back, Runnable more, Runnable start, Runnable savePattern) {
        var v = current;
        var p = k.colors;
        var b = k.body;
        var layout = layout(b, !v.locked && !v.diagnostic, findMode, v.taskNumber > 0);
        taskBadge(k, layout.badge, v);
        boolean hasSteps = !v.plan.stages.isEmpty();
        k.icon(layout.back, Icon.CHEVRON_LEFT, host.backHint(), back);
        k.icon(layout.action(0), Icon.EDIT, zhEn("编辑样板", "Edit pattern"),
                savePattern == null ? null : guarded(v, () -> host.editTreePattern(v)));
        String saveHint = ProductionQueue.get().updatesTreePattern(v.order, v.order.target)
                ? zhEn("手选做法会自动更新样板 · 点击保存整棵树的改动",
                        "Recipe selections update patterns automatically. Click to save tree edits.")
                : zhEn("保存样板 · 根节点和改过的节点", "Save pattern · Root and modified nodes");
        k.icon(layout.action(1), Icon.SAVE, saveHint, guarded(v, savePattern));
        CommanderBars.queueAdd(k, layout.action(2), v.order.isToolUpgrade()
                ? zhEn("工具升级不能重复下单", "Tool upgrades cannot be duplicated")
                : OrderSheet.queueHint(), v.order.isToolUpgrade() ? null : () -> enqueue(v));
        searchButton(k, layout.action(3), v);
        String tip = v.diagnostic ? zhEn("重试", "Retry")
                : v.locked ? zhEn("继续合成", "Resume crafting") : zhEn("开始合成", "Start crafting");
        if (v.displayedSmaller > 0) {
            tip = zhEn("先做 ", "Make ") + HomeStatus.count(v.order.target, v.displayedSmaller)
                    + zhEn("，剩下的不排队", ". The rest will not be queued.");
            start = () -> startSmaller(v);
        } else if (v.draft) {
            start = v.plan.success ? host::submitPatternTree : null;
            if (v.busy) tip += zhEn(" · 当前工作结束后接续", " · Start after current work");
        }
        if (v.readOnly()) tip += zhEn(" · 正在检查", " · Checking");
        else if (!v.plan.success) tip += " · " + OrderMaterials.issue(v.plan);
        String label = v.diagnostic ? zhEn("重试", "Retry") : v.locked ? zhEn("继续", "Resume") : zhEn("开始", "Start");
        k.button(layout.start, label, Icon.PLAY, Style.PRIMARY, tip, guarded(v, start));
        k.icon(layout.more, Icon.MORE, zhEn("更多", "More"), more);
        if (layout.amount.w() > 0) quantityControls(k, layout.amount, v);
        if (layout.toggle.w() > 0) k.icon(layout.toggle, findMode ? Icon.CHEVRON_LEFT : Icon.SEARCH,
                findMode ? zhEn("返回数量", "Quantity") : zhEn("查找节点、展开与缩放", "Find, expand and zoom"), () -> {
                    blurBatches();
                    findMode = !findMode;
                    host.refreshView();
                });
        ItemKey output = v.order.displayTarget();
        String product = RecipeLabels.name(output, output.equals(v.order.target) ? v.order.getIconStack() : null);
        k.paint(layout.title, (w, h, over) -> {
            int count = batch == null ? v.count : batch.next;
            String name = product + QueuePanel.kitSuffix(v.order.isKit());
            String total = HomeStatus.count(output, count);
            if (v.snapshot) name += zhEn(" · 库存快照", " · Stock snapshot");
            int size = h < 25 ? 12 : 15;
            var font = com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(size);
            int amountW = Math.min(w - 4, (int) Math.ceil(font.width(total)));
            int nameW = Math.min(w - amountW - 8, (int) Math.ceil(font.width(name)));
            strong(name, 2, 0, nameW, h, size, p.ink);
            strong(total, nameW + 7, 0, amountW, h, size, p.ink);
            if (over) k.tooltip(name + "  " + total);
        });
        var content = layout.graph;
        if (hasSteps && v.showSteps) {
            // Keep the workstation and materials shelf below the tree even while inspecting live steps.
            boolean beside = content.w() >= 760;
            int width = Math.min(388, Math.max(306, content.w() * 2 / 5));
            int height = Math.min(content.h() / 3, 32 + stepHeight() * Math.min(4, v.plan.stages.size()));
            var details = beside ? content.right(width) : content.bottom(height);
            buildSteps(k, v, details);
            content = beside ? content.before(width + 6) : content.above(height + 4);
        }
        content = MultiblockKitSidebar.build(host, k, v, content, editable(v));
        k.content(content, (x, y, w, h, mx, my) -> {
            canvas.onFocusMaterial(host::focusMaterial);
            graph.draw(x, y, w, h, mx, my);
            if (focusOnDraw != null) {
                canvas.focus(focusOnDraw);
                focusOnDraw = null;
            }
        });
        k.content(layout.status, (x,y,w,h,mx,my) -> canvas.drawStatus(x, y, w, h, mx, my, collapsed));
        if (layout.navigation.w() > 0)
            k.content(layout.navigation, (x,y,w,h,mx,my) -> canvas.drawToolbar(x, y, w, mx, my, collapsed));
    }

    private static int stepHeight() {
        return Math.max(44, UiDensity.current().line);
    }

    private void buildSteps(CommanderWidgets k, View v, CommanderBounds area) {
        var plan = v.plan;
        // Only group changes rebuild the list. The row painters read the current clock every frame.
        int[] order = OrderTiming.displayOrder(OrderTiming.timeline(plan));
        var p = k.colors;
        k.paint(area.top(27), (w, h, over) -> {
            var schedule = OrderTiming.timeline(plan);
            strong(OrderTiming.progress(schedule), 2, 0, w - 4, h, 12, p.ink);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            if (over) k.tooltip(OrderTiming.summary(plan, schedule, OrderTiming.live(plan)));
        });
        k.virtualList("tree_steps_" + v.order.entryId, area.below(28), order.length, stepHeight(), 28,
                i -> plan.stages.get(order[i]).recipe.primaryOutput, null,
                (i, w, h, over) -> OrderTiming.drawStep(k, plan, OrderTiming.timeline(plan), order[i], w, h, over),
                (i, button) -> {
                    if (button == 0) host.focusMaterial(plan.stages.get(order[i]).recipe.primaryOutput);
                });
    }

    private void quantityControls(CommanderWidgets k, CommanderBounds b, View v) {
        var p = k.colors;
        boolean fluid = TerminalCatalog.fluid(v.order.target);
        b = OrderSheet.presets(k, b, v.order.target, v.plan, v.count, preset -> setAmount(v,
                OrderSheet.presetCount(v.order.target, batch == null ? v.count : batch.next, preset, GuiScreen.isShiftKeyDown())));
        var value = b.inset(28, 0);
        inputOwner = k.ui;
        amountInput = k.ui.registerInput("tree_order_amount", Integer.toString(v.count),
                fluid ? zhEn("输入升数", "Liters") : zhEn("输入数量", "Quantity"), QuantityExpression.MAX_LENGTH);
        amountInput.imeEnabled = false;
        amountInput.selectAllOnFocus = true;
        amountInput.onChange = () -> {
            if (current == null || v.order != current.order || current.locked || current.diagnostic) return;
            cancelSearch();
            var result = readAmount(v.order);
            if (result.valid()) scheduleAmount(current, result.amount());
            else batch = null;
        };
        amountInput.onEscape = () -> batch = null;
        amountInput.onEnter = () -> {
            if (rejectInvalidAmount()) return;
            commit();
            blurBatches();
        };
        k.content(fluid ? value.before(15) : value, (x,y,w,h,mx,my) -> {
            if (!editingAmount()) amountInput.value = Integer.toString(batch == null ? v.count : batch.next);
            k.ui.drawTextInput(null, amountInput, x, y, w, h);
            if (batchHint.visible(amountInput.contains(mx, my), System.nanoTime()))
                k.tooltip(fluid ? zhEn("直接输入升数 · 快捷键按配方批数换算", "Type liters · Presets use recipe batches")
                        : zhEn("输入数量或用滚轮调整", "Type or scroll to adjust"));
        });
        if (fluid) k.paint(value.right(15), (w,h,over) -> center("L", 0, 0, w, h, 12, p.muted));
        String stepHint = OrderSheet.stepHint(fluid);
        k.icon(b.left(27), Icon.MINUS, zhEn("减少数量 · ", "Decrease quantity · ") + stepHint, () -> adjust(v, -1));
        k.icon(b.right(27), Icon.PLUS, zhEn("增加数量 · ", "Increase quantity · ") + stepHint, () -> adjust(v, 1));
    }

    private static boolean hasExport(ProductionPlan plan) {
        return !plan.stages.isEmpty() || !plan.missing.isEmpty() || plan.hasFailedRoute();
    }

    void displayActions(LiquidWidgets ui, View v, java.util.List<LiquidWidgets.MenuOption> actions) {
        if (!v.plan.stages.isEmpty()) actions.add(LiquidWidgets.MenuOption.item(
                zhEn("步骤", "Steps"), v.showSteps, () -> {
                    stepsExpanded = !v.showSteps;
                    host.refreshView();
                }));
        if (NeiPlanExport.available() && hasExport(v.plan))
            actions.add(LiquidWidgets.MenuOption.action(zhEn("导出到 NEI 书签", "Export to NEI bookmarks"),
                    Icon.DOWNLOAD, false, () -> {
                        if (v.equals(current) && !v.readOnly() && batch == null) exportMenu(ui, v.plan);
                        else host.showToast(zhEn("请等待重算完成", "Wait for the updated plan"));
                    }));
    }

    private void exportMenu(LiquidWidgets ui, ProductionPlan plan) {
        var totals = com.gtnhrts.ui.planner.RecipeTreeSummary.from(plan);
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        if (!totals.missing.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("缺少的材料", "Missing items"), false,
                () -> export.start(plan, NeiPlanExport.Kind.MISSING, host::showToast)));
        if (!totals.materials.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("全部原料", "All materials"), false,
                () -> export.start(plan, NeiPlanExport.Kind.MATERIALS, host::showToast)));
        if (!plan.stages.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("本单做法", "Recipes"), false,
                () -> export.start(plan, NeiPlanExport.Kind.RECIPES, host::showToast)));
        if (!options.isEmpty()) ui.openContextMenu("export_bom", host.pointerX(), host.pointerY(),
                zhEn("导出到 NEI 书签", "Export to NEI"), options);
    }

    private boolean findMode;

    record Layout(CommanderBounds back, CommanderBounds badge, CommanderBounds title, CommanderBounds status, CommanderBounds icons,
                  CommanderBounds start, CommanderBounds more, CommanderBounds amount, CommanderBounds navigation,
                  CommanderBounds toggle, CommanderBounds graph) {
        CommanderBounds action(int index) {
            if (icons.w() >= 80) return icons.cell(index, 4, 2);
            var pair = index < 2 ? icons.top(18) : icons.bottom(18);
            return pair.cell(index % 2, 2, 0);
        }
    }

    static Layout layout(CommanderBounds body, boolean quantity, boolean findMode, boolean formal) {
        var header = body.top(36);
        // On tiny windows stack the four tools in two pairs so the presets and search still fit.
        boolean tiny = body.w() < 346;
        int pitch = tiny ? 18 : Math.max(22, Math.min(35, (header.w() - 126) / 6));
        var back = header.left(pitch);
        var more = header.right(pitch);
        var start = header.before(pitch + 2).right(header.w() >= 430 ? 96 : header.w() >= 320 ? 78 : 62);
        var icons = header.before(pitch + start.w() + 6).right(tiny ? 36 : 4 * pitch);
        var info = header.after(pitch + 2).before(icons.w() + start.w() + pitch + 10);
        var row = body.below(39).top(30);
        int badgeWidth = tiny ? 64 : formal ? (body.w() >= 480 ? 128 : 88) : 68;
        CommanderBounds badge;
        if (tiny || info.w() >= badgeWidth + 94) {
            badge = info.left(badgeWidth);
            info = info.after(badgeWidth + 6);
        } else {
            badge = row.right(badgeWidth);
            row = row.before(badgeWidth + 4);
        }
        var title = info.w() >= 340 ? info.left(Math.min(340, info.w() / 2)) : info.top(18);
        var status = info.w() >= 340 ? info.after(title.w() + 4) : info.below(18);
        boolean compact = quantity && row.w() < 466;
        var toggle = row.right(compact ? 26 : 0);
        if (compact) row = row.before(29);
        int amountWidth = !quantity ? 0 : compact ? (findMode ? 0 : row.w())
                : Math.min(520, Math.max(230, row.w() / 2));
        var amount = row.left(amountWidth);
        var navigation = amountWidth == 0 ? row : row.after(amountWidth + 6);
        return new Layout(back, badge, title, status, icons, start, more, amount, navigation, toggle, body.below(73));
    }

    private void enqueue(View v) {
        if (current == null || current.order != v.order || v.order.isToolUpgrade()) return;
        var queue = ProductionQueue.get();
        if (v.draft ? host.patternTree.entry() != v.order
                : queue.findByEntryId(v.order.entryId) != v.order && queue.getLastDiagnosticEntry() != v.order) return;
        commit(true);
        var entry = v.draft ? v.order : v.order.previewWithCount(v.order.getCount());
        boolean first = GuiScreen.isShiftKeyDown();
        if (!CraftingUiApi.get().enqueueOnly(entry, v.draft || entry.isManualTree(), first)) {
            host.showToast(zhEn("无法加入任务列表，请核对订单", "Could not add this order to tasks"));
            return;
        }
        selectOrder(entry);
        host.focusQueue();
        host.showToast(OrderSheet.queued(first) + " · " + RecipeLabels.name(entry.displayTarget())
                + " " + HomeStatus.count(entry.target, entry.getCount()));
    }
}
