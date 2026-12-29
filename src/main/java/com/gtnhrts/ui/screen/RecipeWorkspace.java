package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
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
        if (selection == RecipeTreeSelection.current()) {
            commit(true);
            if (!temporaryDiagnosis) {
                var draft = host.patternTree.entry();
                if (draft != null) selection.remember(draft, false);
                else if (current != null && current.order != null && !current.diagnostic)
                    selection.remember(current.order, true);
            }
        } else selection = RecipeTreeSelection.current();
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
        batch = next == v.count ? null : new BatchChange(v.order, v.count, next, System.nanoTime() + 180_000_000L);
    }

    private ItemKey focusOnDraw;

    void empty(CommanderWidgets k, View view) {
        var body = k.body;
        if (host.returnToHistory) k.icon(body.top(33).left(30), Icon.CHEVRON_LEFT,
                zhEn("返回合成记录", "Back to history"), host::leaveTree);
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
        k.icon(header.left(30), Icon.CHEVRON_LEFT, host.returnToHistory ? zhEn("返回合成记录", "Back to history")
                : v.draft ? zhEn("返回样板", "Back to patterns")
                : zhEn("返回总览", "Back to overview"), back);
        k.icon(header.right(30), Icon.MORE, zhEn("显示和刷新选项", "Display and refresh options"), more);
        var space = header.after(34).before(36);
        boolean hasSteps = !v.plan.stages.isEmpty();
        if (hasSteps) {
            int width = space.w() < 400 ? 30 : 78;
            String label = v.showSteps ? zhEn("收起步骤", "Hide steps") : zhEn("步骤", "Steps");
            k.button(space.right(width), width == 30 ? "" : label, Icon.STEPS, Style.OUTLINE,
                    zhEn("查看每一步的进度、用时和瓶颈", "View progress, time and bottlenecks"), () -> {
                        stepsExpanded = !v.showSteps;
                        host.refreshView();
                    });
            space = space.before(width + 4);
        }
        if (NeiPlanExport.available() && space.w() >= 340 && hasExport(v.plan)) {
            k.icon(space.right(28), Icon.DOWNLOAD, zhEn("导出到 NEI 书签", "Export to NEI bookmarks"),
                    v.pending || v.stalePlan ? null : () -> exportMenu(k, v.plan));
            space = space.before(32);
        }
        if (v.displayedSmaller > 0) {
            boolean available = v.smaller > 0;
            String amount = v.displayedSmaller + (TerminalCatalog.fluid(v.order.target) ? " L" : zhEn(" 个", ""));
            String label = zhEn("先做 ", "Make ") + amount;
            String tip = available ? zhEn("只下单 ", "Order only ") + amount
                    + zhEn("，剩下的不排队", ". The rest will not be queued.") + "\n" + OrderMaterials.issue(v.plan)
                    : zhEn("正在核对当前能完成的数量", "Checking how many can be completed now");
            int action = Math.min(Math.max(86, space.w() - 72), Math.max(102,
                    37 + (int) Math.ceil(com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(12).width(label))));
            k.button(space.right(action), label, Icon.PLAY, Style.PRIMARY, tip, available ? () -> startSmaller(v) : null);
            space = space.before(action + 5);
        } else if (v.draft) {
            boolean ready = !v.pending && !v.stalePlan && v.plan.success;
            String startLabel = zhEn("开始合成", "Start");
            int action = space.w() < 222 ? 33 : 92;
            String startTip = !ready ? (v.pending || v.stalePlan ? zhEn("正在检查材料和设备", "Checking materials and stations")
                    : startLabel + " · " + OrderMaterials.issue(v.plan))
                    : v.busy ? zhEn("队列已有任务，将自动排到队尾", "Queue busy; appends to the end of the queue")
                    : zhEn("立即开始合成", "Start crafting now");
            k.button(space.right(action), startLabel, Icon.PLAY, Style.PRIMARY, startTip,
                    ready ? () -> host.submitPatternTree() : null);
            space = space.before(action + 5);
        } else if (start != null && space.w() >= 135) {
            String action = v.diagnostic ? zhEn("重试", "Retry")
                    : v.locked ? zhEn("继续合成", "Resume") : zhEn("开始合成", "Start");
            k.button(space.right(90), action, Icon.PLAY, Style.PRIMARY, null, v.readOnly() ? null : start);
            space = space.before(96);
        }
        if (savePattern != null && space.w() >= 120) {
            int saveW = space.w() >= 280 ? 94 : 33;
            k.button(space.right(saveW), saveW > 40 ? zhEn("保存样板", "Save pattern") : "", Icon.SAVE, Style.OUTLINE,
                    zhEn("保存根节点和本次改过的节点为样板", "Save the root and modified nodes as patterns"),
                    v.readOnly() ? null : savePattern);
            space = space.before(saveW + 6);
            int editW = space.w() >= 180 ? 92 : 33;
            String label = zhEn("编辑样板", "Edit pattern");
            k.button(space.right(editW), editW > 40 ? label : "", Icon.EDIT, Style.OUTLINE, label, v.readOnly() ? null : () -> {
                if (current == null || current.order != v.order || current.plan == null) return;
                commit(true);
                host.editTreePattern(current);
            });
            space = space.before(editW + 6);
        }
        if (!v.locked && !v.diagnostic) {
            if (space.w() < 440) {
                header = b.below(35).top(29).left(v.draft ? 610 : 510);
                b = b.below(33);
            } else {
                header = space.right(Math.min(v.draft ? 488 : 388, space.w() - 150));
                space = space.before(header.w() + 5);
            }
            quantityControls(k, header, v);
        }
        var title = space;
        ItemKey output = v.order.displayTarget();
        String product = RecipeLabels.name(output, output.equals(v.order.target) ? v.order.getIconStack() : null);
        k.paint(title, (w, h, over) -> {
            int count = batch == null ? v.count : batch.next;
            String name = product + "  " + HomeStatus.count(output, count);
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
        if (v.draft) {
            int width = b.w() >= 440 ? 96 : 76;
            OrderSheet.queueButton(k, b.right(width), () -> {
                if (host.patternTree.entry() != v.order || current == null || current.order != v.order) return;
                commit(true); // 连点预设数量后立即入队，也应使用最后一次点击的值。
                if (!CraftingUiApi.get().enqueueOnly(v.order, true)) return;
                selectOrder(v.order);
                host.focusQueue();
                host.showToast(zhEn("已加入队列 · ", "Added to queue · ") + RecipeLabels.name(v.order.displayTarget())
                        + " " + HomeStatus.count(v.order.target, v.order.getCount()));
            }, null);
            b = b.before(width + 6);
        }
        b = OrderSheet.presets(k, b, v.order.target, v.plan, v.count, next -> setAmount(v, next));
        var value = b.inset(28, 0);
        inputOwner = k.ui;
        amountInput = k.ui.registerInput("tree_order_amount", Integer.toString(v.count),
                fluid ? zhEn("输入升数", "Liters") : zhEn("输入数量", "Quantity"), QuantityExpression.MAX_LENGTH);
        amountInput.imeEnabled = false;
        amountInput.selectAllOnFocus = true;
        amountInput.onChange = () -> {
            if (current == null || v.order != current.order || current.locked || current.diagnostic) return;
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

    private void exportMenu(CommanderWidgets k, ProductionPlan plan) {
        var totals = com.gtnhrts.ui.planner.RecipeTreeSummary.from(plan);
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        if (!totals.missing.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("缺少的材料", "Missing items"), false,
                () -> export.start(plan, NeiPlanExport.Kind.MISSING, host::showToast)));
        if (!totals.materials.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("全部原料", "All materials"), false,
                () -> export.start(plan, NeiPlanExport.Kind.MATERIALS, host::showToast)));
        if (!plan.stages.isEmpty()) options.add(LiquidWidgets.MenuOption.item(zhEn("本单做法", "Recipes"), false,
                () -> export.start(plan, NeiPlanExport.Kind.RECIPES, host::showToast)));
        if (!options.isEmpty()) k.ui.openContextMenu("export_bom", host.pointerX(), host.pointerY(),
                zhEn("导出到 NEI 书签", "Export to NEI"), options);
    }
}
