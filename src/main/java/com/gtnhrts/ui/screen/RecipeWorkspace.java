package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeOptimizer;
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
                boolean showSteps, int active, int done, int smaller, int displayedSmaller, boolean showLoading) {
        boolean readOnly() { return pending || stalePlan || snapshot; }
    }

    static int displayedSmaller(int result, boolean checking, int previous) {
        return checking || result < 0 ? Math.max(0, previous) : result;
    }

    private final RecipeOptimizer optimizer = new RecipeOptimizer();
    private record Search(QueueEntry row, long version, ProductionPlan plan, long patterns,
                          PatternTreeDraft.Environment environment, boolean optimize) {}
    private Search search;
    private RecipeOptimizer.Result proposal;

    void cancelSearch() {
        if (search == null) return;
        optimizer.cancel();
        search = null;
        proposal = null;
        host.refreshView();
    }

    private boolean editable(View v) {
        return v != null && !v.readOnly() && !v.locked && v.order != null && !v.order.isToolUpgrade()
                && !TaskManager.get().isQuantityLocked(v.order) && hasTree(v.plan)
                && (v.draft ? host.patternTree.plan() == v.plan && host.patternTree.entry() == v.order
                : v.order.getLastPlan() == v.plan && (ProductionQueue.get().findByEntryId(v.order.entryId) == v.order
                || ProductionQueue.get().getLastDiagnosticEntry() == v.order));
    }

    private void startSearch(View view, boolean optimize) {
        if (!view.equals(current) || !editable(view) || batch != null || search != null) {
            host.showToast(zhEn("请等待重算完成", "Wait for the updated plan"));
            return;
        }
        search = new Search(view.order, view.order.editVersion(), view.plan, ProductionQueue.get().manualPinsRevision(),
                PatternTreeDraft.Environment.current(), optimize);
        CraftingUiApi.get().startRecipeSearch(optimizer, view.order, view.plan, optimize);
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
        if (proposal != null || optimizer.running()) return;
        proposal = optimizer.result();
        if (proposal == null) {
            host.showToast(optimizer.failed() ? zhEn("配方复算失败，请重试", "Recipe check failed. Try again.")
                    : optimizer.expired() ? zhEn("已到时间上限，未更改做法", "Time limit reached. Recipes unchanged.")
                    : search.optimize ? zhEn("当前已是较优方案", "No better plan found")
                    : zhEn("没有可补齐的做法", "No additional recipes found"));
            cancelSearch();
        } else if (search.optimize) host.refreshView();
        else apply(proposal);
    }

    private void apply(RecipeOptimizer.Result result) {
        if (result != proposal || !validSearch() || !optimizer.apply(current.order, result)) {
            host.showToast(zhEn("方案已过期，请重新计算", "Plan expired. Recalculate first."));
        } else {
            boolean optimize = search.optimize;
            host.refreshRoute(current.order, false);
            host.showToast(optimize ? zhEn("已应用更优方案", "Better plan applied")
                    : zhEn("已补齐 " + result.choices().size() + " 个做法", "Added " + result.choices().size() + " recipes"));
        }
        cancelSearch();
    }

    private void searchBar(CommanderWidgets k, CommanderBounds bar, View v) {
        var result = proposal;
        if (search == null) {
            boolean missing = v.plan.hasMissingPattern() || !v.order.isKit() && v.plan.rootTree.recipe == null;
            k.button(bar.cell(0, 2, 4), zhEn("自动找配方", "Find recipes"), null,
                    missing ? Style.PRIMARY : Style.OUTLINE,
                    zhEn("只补齐本单，不保存样板", "Fill gaps in this order without saving patterns"),
                    () -> startSearch(v, false));
            k.button(bar.cell(1, 2, 4), zhEn("继续寻优", "Optimize"), null, Style.OUTLINE,
                    v.plan.success ? zhEn("最多比较 48 个方案，4 秒内结束", "Compare up to 48 alternatives in 4 seconds")
                            : zhEn("请先补齐材料和机器", "Resolve missing materials and machines first"),
                    v.plan.success ? () -> startSearch(v, true) : null);
        } else if (result == null) {
            boolean optimize = search.optimize;
            k.paint(bar.before(102), (w,h,over) -> strong(optimize
                    ? zhEn("寻优中 · 已比较 " + optimizer.compared() + " 个方案", "Optimizing · " + optimizer.compared() + " compared")
                    : zhEn("正在查找配方…", "Finding recipes…"), 2, 0, w - 4, h, 12, k.colors.ink));
            k.button(bar.right(98), optimize ? zhEn("停止寻优", "Stop") : zhEn("取消", "Cancel"), Style.OUTLINE, this::cancelSearch);
        } else {
            var a = result.before();
            var b = result.after();
            String change = zhEn("找到更优方案 · ", "Better plan · ") + OrderTiming.duration(a.ticks()) + " → "
                    + OrderTiming.duration(b.ticks()) + zhEn(" · 工序 ", " · Steps ") + a.steps() + " → " + b.steps()
                    + zhEn(" · 耗材 ", " · Materials ") + a.materials() + " → " + b.materials();
            k.paint(bar.before(132), (w,h,over) -> {
                strong(change, 2, 0, w - 4, h, 12, k.colors.trmOk());
                if (over) k.tooltip(change);
            });
            k.button(bar.right(128).left(62), zhEn("应用", "Apply"), Style.PRIMARY, () -> apply(result));
            k.button(bar.right(62), zhEn("忽略", "Ignore"), Style.OUTLINE, this::cancelSearch);
        }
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
        if (!view.equals(current) || batch != null || view.smaller <= 0 || view.smaller >= view.count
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
                pending = !snapshot && (preview != null || cr.showPreviewLoading(live));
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
        }
        boolean liveSteps = plan != null && !plan.stages.isEmpty() && OrderTiming.live(plan);
        boolean showSteps = stepsExpanded == null ? liveSteps : stepsExpanded;
        var time = liveSteps && showSteps ? OrderTiming.timeline(plan) : null;
        boolean locked = row == null || !draft && (row.isToolUpgrade() || TaskManager.get().isQuantityLocked(row));
        boolean sameOrder = current != null && current.order == row;
        boolean checking = pending || stalePlan || batch != null;
        int result = smaller(row, plan, locked || checking || preview != null);
        int previous = sameOrder && !locked && hasTree(plan) ? current.displayedSmaller : 0;
        if (!pending || hasTree(plan)) loadingSince = 0;
        else if (!sameOrder || loadingSince == 0) loadingSince = System.nanoTime();
        boolean loading = loadingSince != 0 && System.nanoTime() - loadingSince >= 250_000_000L;
        current = new View(row, plan, pending, stalePlan, snapshot, locked,
                diagnostic, missingOnly, draft, row == null ? 0 : row.getCount(), q.requiresPatterns(),
                draft ? TaskManager.get().willAppendOrder() : TaskManager.get().terminalBusy(),
                showSteps, time == null ? -1 : time.activeCount(), time == null ? -1 : time.doneCount(),
                Math.max(0, result), displayedSmaller(result, checking, previous), loading);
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

    private void scheduleAmount(View v, int next) {
        cancelSearch();
        batch = next == v.count ? null : new BatchChange(v.order, v.count, next, System.nanoTime() + 180_000_000L);
    }

    private ItemKey focusOnDraw;

    void empty(CommanderWidgets k, View view) {
        var body = k.body;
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

    void build(CommanderWidgets k, RecipeTreeCanvas canvas, CommanderWidgets.Content graph,
               Runnable back, Runnable more, Runnable start, Runnable savePattern) {
        var v = current;
        var p = k.colors;
        var b = k.body;
        var header = b.top(33);
        k.icon(header.left(30), Icon.CHEVRON_LEFT, host.backHint(), back);
        var tools = toolbar(header);
        boolean hasSteps = !v.plan.stages.isEmpty();
        boolean editable = savePattern != null && !v.readOnly();
        k.icon(tools.cell(0, 5, 3), Icon.EDIT, zhEn("编辑样板", "Edit pattern"), !editable ? null : () -> {
            if (current == null || current.order != v.order || current.plan == null) return;
            commit(true);
            host.editTreePattern(current);
        });
        k.icon(tools.cell(1, 5, 3), Icon.SAVE, zhEn("保存样板 · 根节点和改过的节点",
                "Save pattern · Root and modified nodes"), editable ? savePattern : null);
        CommanderBars.queueAdd(k, tools.cell(2, 5, 3), v.order.isToolUpgrade()
                ? zhEn("工具升级不能重复下单", "Tool upgrades cannot be duplicated")
                : OrderSheet.queueHint(), v.order.isToolUpgrade() ? null : () -> enqueue(v));
        String tip = v.diagnostic ? zhEn("重试", "Retry")
                : v.locked ? zhEn("继续合成", "Resume crafting") : zhEn("开始合成", "Start crafting");
        if (v.displayedSmaller > 0) {
            tip = zhEn("先做 ", "Make ") + HomeStatus.count(v.order.target, v.displayedSmaller)
                    + zhEn("，剩下的不排队", ". The rest will not be queued.");
            start = v.smaller > 0 ? () -> startSmaller(v) : null;
        } else if (v.draft) {
            start = v.plan.success ? host::submitPatternTree : null;
            if (v.busy) tip += zhEn(" · 忙时排到队尾", " · Append if busy");
        }
        if (v.readOnly()) tip += zhEn(" · 正在检查", " · Checking");
        else if (!v.plan.success) tip += " · " + OrderMaterials.issue(v.plan);
        k.button(tools.cell(3, 5, 3), "", Icon.PLAY, Style.PRIMARY, tip, v.readOnly() ? null : start);
        k.icon(tools.cell(4, 5, 3), Icon.MORE, zhEn("更多", "More"), more);
        boolean controls = editable(v);
        boolean inline = controls && search == null && b.w() >= 468 && !v.diagnostic;
        if (!v.locked && !v.diagnostic) {
            var amount = b.below(35).top(29);
            quantityControls(k, (inline ? amount.before(228) : amount).left(580), v);
            if (inline) searchBar(k, amount.right(222), v);
            b = b.below(33);
        }
        if (controls && !inline) {
            var bar = b.below(35).top(29);
            searchBar(k, search == null ? bar.left(230) : bar, v);
            b = b.below(33);
        }
        var title = header.after(34).before(tools.w() + 4);
        ItemKey output = v.order.displayTarget();
        String product = RecipeLabels.name(output, output.equals(v.order.target) ? v.order.getIconStack() : null);
        k.paint(title, (w, h, over) -> {
            int count = batch == null ? v.count : batch.next;
            String name = product + QueuePanel.kitSuffix(v.order.isKit()) + "  " + HomeStatus.count(output, count);
            if (v.snapshot) name += zhEn(" · 库存快照", " · Stock snapshot");
            strong(name, 2, 0, w - 3, h, 15, p.ink);
            if (over) k.tooltip(name);
        });
        var content = b.below(38);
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

    static CommanderBounds toolbar(CommanderBounds header) {
        return header.right(Math.min(172, Math.max(122, header.w() - 160)));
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
            host.showToast(zhEn("无法加入队列，请核对订单", "Could not queue this order"));
            return;
        }
        selectOrder(entry);
        host.focusQueue();
        host.showToast(OrderSheet.queued(first) + " · " + RecipeLabels.name(entry.displayTarget())
                + " " + HomeStatus.count(entry.target, entry.getCount()));
    }
}
