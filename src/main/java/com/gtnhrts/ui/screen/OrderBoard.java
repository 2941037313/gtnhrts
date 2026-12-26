package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CraftingUiApi.ActiveJobSnapshot;
import com.gtnhrts.api.ui.CraftingUiApi.QueueEntrySnapshot;
import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import java.util.ArrayList;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Queue rows keep their stable IDs. A refreshed list may never redirect a pending click to a different order. */
final class OrderBoard {
    static final int TILE_WIDTH = 64, TILE_HEIGHT = 42;

    enum State {
        RUN(Icon.PLAY, "进行中", "Running"), QUEUED(Icon.CLOCK, "排队", "Queued"),
        PAUSED(Icon.PAUSE, "已暂停", "Paused"), WAIT(Icon.CLOCK, "等待", "Waiting"),
        SUPPLIES(Icon.WARNING, "缺料", "Missing"), STATION(Icon.ERROR, "缺设备", "Station"), BLOCKED(Icon.WARNING, "异常", "Blocked");

        final Icon icon;
        private final String zh, en;
        State(Icon icon, String zh, String en) { this.icon = icon; this.zh = zh; this.en = en; }
        String label() { return zhEn(zh, en); }
        boolean issue() { return this != QUEUED && this != RUN; }
        int ink(RtsTheme.Palette p) {
            return switch (this) {
                case RUN -> p.accent;
                case QUEUED -> p.muted;
                case PAUSED, WAIT, SUPPLIES -> p.trmWarn();
                default -> p.trmDanger();
            };
        }
    }

    private record RowKey(String id, int count, boolean selected, State state, boolean executing, ProductionPlan plan) {}
    private record Model(List<RowKey> rows, boolean paused, boolean running, boolean working,
                         boolean busy, ProductionPlan activePlan) {}
    private final LiquidCommanderScreen host;
    private final CraftingUiApi crafting = CraftingUiApi.get();
    private final TaskManager tasks = TaskManager.get();
    private List<QueueEntrySnapshot> orders = List.of();
    private ActiveJobSnapshot job;
    private TaskReport report;
    private QueueEntrySnapshot active;
    private String viewedId;
    private boolean issuesOnly, revealSelection;
    private List<QueueEntrySnapshot> issues = List.of();
    private final java.util.Map<String, State> states = new java.util.HashMap<>();
    private Model model = new Model(List.of(), false, false, false, false, null);

    OrderBoard(LiquidCommanderScreen host) { this.host = host; }

    void update(List<QueueEntrySnapshot> orders, ActiveJobSnapshot job, TaskReport report) {
        this.orders = orders;
        this.job = job;
        this.report = report;
        active = null;
        states.clear();
        var problems = new ArrayList<QueueEntrySnapshot>();
        var keys = new ArrayList<RowKey>(orders.size());
        boolean previewPending = crafting.isPreviewPending();
        boolean viewedStillQueued = false;
        for (var item : orders) {
            if (viewedId != null && viewedId.equals(item.entryId)) viewedStillQueued = true;
            var row = ProductionQueue.get().findByEntryId(item.entryId);
            boolean executing = tasks.isExecutingEntry(row);
            if (executing) active = item;
            var plan = item.lastPlan;
            boolean stale = plan != null && !plan.success && (crafting.showingPreviousSnapshot() || crafting.showPreviewLoading(plan));
            var state = state(executing, tasks.isQuantityLocked(row), job, report, stale ? null : plan);
            states.put(item.entryId, state);
            if (state.issue() || (issuesOnly && previewPending && viewedId != null && viewedId.equals(item.entryId)))
                problems.add(item);
            keys.add(new RowKey(item.entryId, item.count, item.selected, state, executing, plan));
        }
        issues = problems;
        if (orders.isEmpty()) issuesOnly = false;
        if (viewedId != null && (!viewedStillQueued || (!previewPending && current() == null))) viewedId = null;
        model = new Model(keys, job != null && job.isPausedOrSuspended(), tasks.isRunningQueue(), job != null && job.active,
                tasks.terminalBusy(), job == null ? null : job.plan);
    }

    Object layoutKey() { return List.of(model, issuesOnly); }

    Object inventoryKey() { return model.rows(); }

    int faultCount() {
        int count = 0;
        for (var state : states.values()) if (state == State.BLOCKED || state == State.STATION || state == State.SUPPLIES) count++;
        return count;
    }

    boolean inventorySummary(CommanderWidgets k, CommanderBounds area) {
        if (orders.isEmpty()) return false;
        if (area.w() < 170) {
            k.button(area.top(28), zhEn("合成队列", "Queue") + " · " + orders.size(), Icon.LIST, Style.TEXT,
                    null, () -> host.openCraftingSubTab("queue"));
        } else orderRows(k, "inventory_orders", area, orders);
        return true;
    }

    // Only expand on entry to the dedicated queue. Refreshes keep the player's expanded/collapsed state.
    void showQueueDetails() {
        var item = initialOrder(visible(), active);
        viewedId = item == null ? null : item.entryId;
        revealSelection = viewedId != null;
    }

    static QueueEntrySnapshot initialOrder(List<QueueEntrySnapshot> visible, QueueEntrySnapshot active) {
        if (visible.isEmpty()) return null;
        if (active != null && visible.contains(active)) return active;
        for (var item : visible) if (item.selected) return item;
        return visible.get(0);
    }

    boolean back() {
        if (viewedId == null) return false;
        viewedId = null;
        host.refreshView();
        return true;
    }

    private void select(QueueEntrySnapshot item) {
        int index = host.indexOfEntry(item);
        if (index < 0) return;
        var live = ProductionQueue.get().findByEntryId(item.entryId);
        if (live == null || !item.target.equals(live.target) || item.count != live.getCount()) {
            host.refreshView();
            return;
        }
        revealSelection = true;
        crafting.setSelectedQueueIndex(index);
        viewedId = item.entryId;
        host.focusQueue();
    }

    void open(QueueEntrySnapshot item) {
        issuesOnly = false;
        host.openCraftingSubTab("queue");
        select(item);
    }

    private boolean active(QueueEntrySnapshot item) { return item != null && active != null && item.entryId.equals(active.entryId); }
    private boolean locked(QueueEntrySnapshot item) {
        return tasks.isQuantityLocked(ProductionQueue.get().findByEntryId(item.entryId));
    }

    static State state(boolean executing, boolean locked, ActiveJobSnapshot job, TaskReport report, ProductionPlan plan) {
        if (executing) {
            if ((job != null && job.isPausedOrSuspended()) || (report != null && report.state() == TaskReport.State.PAUSED))
                return State.PAUSED;
            if (report != null && report.alert()) return report.stopped() ? State.BLOCKED : State.WAIT;
            return State.RUN;
        }
        if (locked) return State.PAUSED;
        if (plan == null || plan.success) return State.QUEUED;
        if (!plan.routeStationShortfalls.isBlank()) return State.STATION;
        return !plan.missing.isEmpty() ? State.SUPPLIES : State.BLOCKED;
    }

    private ProductionTimeline time(QueueEntrySnapshot item, ProductionPlan plan) {
        var running = tasks.getActiveJob();
        return (item == null || active(item)) && running != null && running.getPlan() == plan ? running.timeline() : plan.timeline();
    }

    private ProductionPlan timedPlan(QueueEntrySnapshot item) {
        boolean live = active(item) && job != null && job.active;
        var plan = live ? job.plan : item.lastPlan;
        if (plan == null || !plan.success || plan.stages.isEmpty()) return null;
        return live || item.target.equals(plan.target) && item.count == plan.targetCount ? plan : null;
    }

    private String timingTip(QueueEntrySnapshot item) {
        var plan = timedPlan(item);
        String detail = plan == null ? "" : "\n" + OrderTiming.summary(plan, time(item, plan), active(item));
        // Compact layouts may have no room for a separate total in the header.
        return orders.size() > 1 ? detail + "\n" + queueTime().label() : detail;
    }

    private record QueueTime(long total, boolean partial) {
        String label() {
            return zhEn("队列", "Queue ") + OrderTiming.queue(total, partial, false);
        }
    }

    private QueueTime queueTime() {
        long total = 0;
        boolean partial = false;
        for (var order : orders) {
            var plan = timedPlan(order);
            if (plan == null) { partial = true; continue; }
            var schedule = time(order, plan);
            total = ProductionTimeline.add(total, schedule.remainingTicks());
            partial |= schedule.overdue();
        }
        return new QueueTime(total, partial);
    }

    private void drawQueueTime(CommanderWidgets k, int w, int h, boolean over) {
        var time = queueTime();
        text(OrderTiming.queue(time.total, time.partial, w < 95), 0, 0, w, h, 11, k.colors.muted);
        if (over) k.tooltip(time.label()
                + (time.partial ? zhEn("\n仅统计已有估时的加工，部分任务尚待核对。", "\nOnly estimated work is included.") : "")
                + zhEn("\n不含走路、缺电和网络等待。", "\nExcludes travel, power and network delays."));
    }

    private void paintOrder(CommanderWidgets k, QueueEntrySnapshot item, State state, int w, int h, boolean over) {
        var p = k.colors;
        int ink = state.ink(p);
        int half = h / 2, start = 34;
        String amount = "×" + (item.count >= 100000 ? TerminalCatalog.badge(item.target, item.count)
                : HomeStatus.count(item.target, item.count));
        int width = Math.min(w / 2, 6 + (int) Math.ceil(RtsTrueTypeFont.regular(11).width(amount)));
        strong(item.displayName, start, 0, w - start - width - 6, half, 13, p.ink);
        right(amount, w - width - 4, 0, width, half, 11, p.ink);
        var glyph = state.icon != null ? state.icon : state == State.WAIT ? Icon.CLOCK
                : state == State.STATION ? Icon.ERROR : Icon.WARNING;
        RtsIcons.draw(glyph, start + 6, half + (h - half) / 2d, 12, ink);
        String description = state.label();
        if (active(item) && report != null) description += " · " + report.subtitle();
        else if (item.lastPlan != null && state.issue() && !item.lastPlan.success)
            description += " · " + OrderMaterials.issue(item.lastPlan);
        text(description, start + 16, half - 1, w - start - 20, h - half, 11, ink);
        if (over) k.tooltip(item.displayName + " " + amount + " · " + state.label() + timingTip(item));
    }

    private void orderRows(CommanderWidgets k, String id, CommanderBounds area, List<QueueEntrySnapshot> items) {
        var p = k.colors;
        k.virtualList(id, area, items.size(), UiDensity.current().order, 22, i -> items.get(i).target,
                i -> items.get(i).iconStack, (i,w,h,over) -> {
            var item = items.get(i);
            if (over) rect(0, 0, w, h - 1, 3, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            paintOrder(k, item, states.getOrDefault(item.entryId, State.QUEUED), w, h, over);
        }, (i, mouse) -> {
            if (mouse == 1) host.showEntry(items.get(i));
            else if (mouse == 0) open(items.get(i));
        });
    }

    private List<QueueEntrySnapshot> visible() { return issuesOnly ? issues : orders; }

    private QueueEntrySnapshot current() {
        if (viewedId == null) return null;
        for (var item : visible()) if (viewedId.equals(item.entryId)) return item;
        return null;
    }

    private record Preview(ProductionQueue.QueueEntry row, ProductionPlan plan, boolean checking) {
        boolean tree() { return row != null && plan != null && plan.rootTree != null; }
    }
    private enum Detail { TREE, STEPS, MATERIALS }
    private record QueueView(Model model, boolean issuesOnly, String viewedId, Preview preview, Detail detail) {}
    private Preview preview;
    private List<OrderMaterials.Line> materials = List.of();
    private Detail detail = Detail.TREE;
    private final java.util.Set<String> folded = new java.util.HashSet<>();
    private final VirtualGrid.Position allPosition = new VirtualGrid.Position();
    private final VirtualGrid.Position issuePosition = new VirtualGrid.Position();

    // Read the same published plan as the full recipe tree. Viewing an order never schedules work.
    Object queueLayoutKey() {
        var item = current();
        var row = item == null ? null : ProductionQueue.get().findByEntryId(item.entryId);
        var next = previewFor(item, row);
        if (preview == null || preview.row != row) {
            folded.clear();
            detail = Detail.TREE;
        }
        if (preview == null || preview.plan != next.plan) materials = OrderMaterials.rows(next.plan);
        preview = next;
        if (next.plan != null && !next.tree() && detail == Detail.TREE) detail = Detail.STEPS;
        if (next.plan != null && next.plan.stages.isEmpty() && detail == Detail.STEPS) detail = Detail.MATERIALS;
        return new QueueView(model, issuesOnly, viewedId, preview, detail);
    }

    private Preview previewFor(QueueEntrySnapshot item, ProductionQueue.QueueEntry row) {
        if (row == null || !row.target.equals(item.target) || row.getCount() != item.count)
            return new Preview(null, null, false);
        if (active(item) && job != null && job.active) return new Preview(row, job.plan, false);
        boolean pending = crafting.isPreviewPending();
        var draft = crafting.previewTree(row);
        var plan = draft != null && draft.rootTree != null ? draft : row.getLastPlan();
        if (plan != null && (!row.target.equals(plan.target)
                || plan.targetCount != item.count && !tasks.isQuantityLocked(row))) plan = null;
        if (plan == null && pending && preview != null && preview.row == row && preview.plan != null
                && row.target.equals(preview.plan.target)
                && (preview.plan.targetCount == item.count || tasks.isQuantityLocked(row))) {
            plan = preview.plan;
        }
        return new Preview(row, plan, pending || draft != null);
    }

    private void grid(CommanderWidgets k, CommanderBounds area, List<QueueEntrySnapshot> items,
                      QueueEntrySnapshot current) {
        if (area.h() < 1) return;
        var p = k.colors;
        var position = issuesOnly ? issuePosition : allPosition;
        if (revealSelection && current != null)
            position.reveal(items.indexOf(current), VirtualGrid.columns(area, TILE_WIDTH), TILE_HEIGHT, area.h());
        revealSelection = false;
        k.root.child(VirtualGrid.items(k, area, items, position,
                TILE_WIDTH, TILE_HEIGHT, 22, 4, 1,
                (icon, item) -> icon.show(item.target, key -> item.iconStack != null ? item.iconStack
                        : com.gtnhrts.production.recipe.ItemKeyAdapter.toStack(key)), (item, w, h, over) -> {
            boolean picked = current != null && item.entryId.equals(current.entryId);
            var state = states.getOrDefault(item.entryId, State.QUEUED);
            int ink = state.ink(p);
            tileBackground(p, 1, 1, w - 2, h - 2, over, picked);
            String count = TerminalCatalog.badge(item.target, item.count);
            label(count, 26, 1, w - 31, 22, 11, p.ink, true, 1);
            int mid = h - 11;
            String label = state.label();
            int left = Math.max(3, (w - 14 - (int) Math.ceil(RtsTrueTypeFont.regular(11).width(label))) / 2);
            RtsIcons.draw(state.icon, left + 6, mid, 12, ink);
            text(label, left + 14, mid - 9, w - left - 16, 18, 11, ink);
            if (active(item) && job != null && job.active && job.totalStages > 0) {
                rect(2, h - 3, w - 4, 2, 0, p.border);
                rect(2, h - 3, (int) Math.min(w - 4, (long) (w - 4) * job.completedStages / job.totalStages), 2, 0, p.accent);
            }
            if (over) {
                String detail = item.lastPlan != null && state.issue() && !active(item)
                        ? OrderMaterials.issue(item.lastPlan) : "";
                k.tooltip(item.displayName + (detail.isBlank() ? "" : "\n" + detail) + timingTip(item));
            }
        }, (item, button) -> {
            var row = ProductionQueue.get().findByEntryId(item.entryId);
            if (row == null || !item.target.equals(row.target) || item.count != row.getCount()) {
                host.refreshView();
                return;
            }
            if (button == 1) host.showEntry(item);
            else if (button == 0) select(item);
        }));
    }

    private void stepOrder(CommanderWidgets k, CommanderBounds bar, List<QueueEntrySnapshot> visible,
                           QueueEntrySnapshot current) {
        int index = visible.indexOf(current);
        var controls = bar.right(138);
        k.button(bar.before(142).left(118), zhEn("收起详情", "Close details"), Icon.CHEVRON_LEFT,
                Style.TEXT, zhEn("收起任务详情", "Close order details"), this::back);
        k.paint(controls.inset(32, 0), (w,h,over) ->
                center((index + 1) + "/" + visible.size(), 0, 0, w, h, 12, k.colors.ink));
        k.button(controls.left(30), "▲", null, Style.TEXT, zhEn("上一个任务", "Previous order"),
                index <= 0 ? null : () -> select(visible.get(index - 1)));
        k.button(controls.right(30), "▼", null, Style.TEXT, zhEn("下一个任务", "Next order"),
                index + 1 >= visible.size() ? null : () -> select(visible.get(index + 1)));
    }

    private void queueActions(CommanderWidgets k, CommanderBounds bar) {
        int unit = bar.w() < 340 ? 24 : 28;
        k.icon(bar.right(unit), Icon.MORE, zhEn("其他队列操作", "More queue actions"), () -> {
            var options = List.of(
                    LiquidWidgets.MenuOption.action(zhEn("添加合成任务", "Add order"), Icon.QUEUE_ADD, false, host::findPattern),
                    LiquidWidgets.MenuOption.action(zhEn("刷新设备并重算", "Refresh and replan"), Icon.REFRESH, false, host::replanQueue),
                    LiquidWidgets.MenuOption.action(zhEn("存回多余物品", "Store spare items"), Icon.STORAGE, false,
                            () -> host.depositFromHome(host.pointerX(), host.pointerY())),
                    new LiquidWidgets.MenuOption(zhEn("清空队列", "Clear queue"), "", Icon.TRASH, false, true, true, host::clearOrders));
            k.ui.openContextMenu("queue_actions", host.pointerX(), host.pointerY(), zhEn("合成队列", "Craft queue"), options);
        });
        int start = bar.w() >= 300 ? 92 : unit;
        k.button(bar.before(unit + 2).right(start), start == unit ? "" : zhEn("全部开始", "Start all"),
                Icon.PLAY, Style.OUTLINE, zhEn("全部开始", "Start all"), tasks.isRunningQueue() ? null : host::startAllOrders);

        var filters = bar.before(unit + start + 6);
        int alertWidth = issues.isEmpty() && !issuesOnly ? 0 : filters.w() >= 180 ? 88 : 56;
        var all = filters.before(alertWidth);
        int timeWidth = all.w() < 94 ? 0 : Math.min(122, Math.max(50, all.w() - 118));
        var queue = all.before(timeWidth).left(132);
        if (timeWidth > 0) k.paint(all.after(queue.w() + 5), (w,h,over) -> drawQueueTime(k, w, h, over));
        String title = filterCaption(zhEn("合成队列", "Queue"), orders.size(), queue.w() - 23, 12);
        k.button(queue, title, Icon.LIST, issuesOnly ? Style.TEXT : Style.OUTLINE,
                zhEn("全部任务", "All orders"), () -> filter(false));
        if (alertWidth > 0) {
            var alert = filters.right(alertWidth).inset(2, 0);
            String warning = filterCaption(zhEn("异常", "Issues"), issues.size(), alert.w() - 21, 11);
            k.hit(alert, (w, h, over) -> {
                int ink = k.colors.trmDanger();
                if (over || issuesOnly) rect(0, 0, w, h, 4, k.colors.trmDangerSoft());
                RtsIcons.draw(Icon.WARNING, 11, h / 2d, 15, ink);
                center(warning, 20, 0, w - 21, h, 11, ink);
                if (over) k.tooltip(zhEn("仅异常", "Issues only"));
            }, mouse -> { if (mouse == 0) filter(!issuesOnly); });
        }
    }

    // Keep the count legible when the translated filter title no longer fits beside the icon.
    static String filterCaption(String title, int count, int width, int font) {
        String full = title + " " + count;
        return RtsTrueTypeFont.bold(font).width(full) <= width ? full : Integer.toString(count);
    }

    void openIssues() {
        host.openCraftingSubTab("queue");
        filter(true);
    }

    private void filter(boolean issues) {
        if (issuesOnly == issues) return;
        issuesOnly = issues;
        if (current() == null) viewedId = null;
        revealSelection = viewedId != null;
        host.refreshView();
    }

    void build(CommanderWidgets k, CommanderBounds area, PatternEditor editor, TerminalDividers dividers) {
        boolean standalone = editor == null;
        if (standalone && orders.isEmpty()) {
            empty(k, area);
            return;
        }
        if (orders.isEmpty()) {
            var bar = area.top(CraftingLayout.HEADER);
            k.title(bar.left(124), zhEn("合成队列", "Queue"), Icon.LIST);
            k.paint(bar.after(126), (w, h, over) -> text(
                    zhEn("暂无任务 · 中键点击下方物品开始合成", "No orders yet · Middle-click an item below to craft"),
                    0, 0, w, h, 12, k.colors.muted));
            area = area.below(CraftingLayout.SEPARATION);
        }
        var current = current();
        if (!orders.isEmpty()) {
            var items = visible();
            int height = standalone && current == null ? area.h()
                    : dividers.orders(k, area, Math.max(items.size(), 1));
            queueActions(k, area.top(CraftingLayout.HEADER));
            var cells = area.top(height - CommanderBounds.GAP).below(CraftingLayout.SEPARATION);
            if (!items.isEmpty()) grid(k, cells, items, current);
            else k.paint(cells, (w,h,over) -> center(zhEn("没有异常任务", "No issues"), 0,0,w,h,12,k.colors.muted));
            if (standalone && current == null) return;
            area = area.below(height);
        }
        k.section(area);
        if (current != null) {
            stepOrder(k, area.top(26), visible(), current);
            area = selectedBar(k, area.below(28), current);
            if (preview != null && preview.plan != null && (preview.tree() || !preview.plan.stages.isEmpty())) {
                int height = standalone ? area.h() : previewHeight(area, preview);
                if (height >= 64) {
                    preview(k, area.top(height), current, preview);
                    area = area.below(height + CommanderBounds.TOOL_GAP);
                }
            }
        }
        if (!standalone) editor.build(k, area, current == null);
    }

    private int previewHeight(CommanderBounds area, Preview view) {
        // Even a one-step order keeps the remaining recipes within reach.
        int reserve = 2 * host.slotPitch() + CraftingLayout.SEPARATION + CommanderBounds.TOOL_GAP;
        int limit = Math.max(0, area.h() - reserve);
        if (limit < 100) limit = Math.max(0, area.h() - CraftingLayout.SEPARATION - CommanderBounds.TOOL_GAP);
        if (!view.tree() || detail != Detail.TREE) {
            int count = detail == Detail.MATERIALS ? materials.size() : view.plan.stages.size();
            return Math.min(limit, 30 + Math.max(1, Math.min(6, count)) * UiDensity.current().line);
        }
        int branches = view.plan.rootTree.children.size();
        if (view.plan.stages.size() > 2 || branches > 3) return Math.min(limit, 276);
        return Math.min(limit, 30 + Math.max(88, 40 * branches) + Math.min(2, materials.size()) * UiDensity.current().line);
    }

    void empty(CommanderWidgets k, CommanderBounds space) {
        var message = space.top(space.h() / 2).bottom(36);
        k.illustration(space.top(message.y() - space.y() - 6), com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_QUEUE);
        k.paint(message, (w, h, over) -> center(zhEn("还没有合成任务", "No orders yet"), 0, 0, w, h, 14, k.colors.muted));
        var button = space.below(space.h() / 2).top(34);
        k.button(button.inset(Math.max(0, button.w() - 130) / 2, 0), zhEn("选择物品", "Choose an item"),
                Icon.QUEUE_ADD, Style.PRIMARY, null, host::findPattern);
    }

    private CommanderBounds selectedBar(CommanderWidgets k, CommanderBounds area, QueueEntrySnapshot item) {
        var p = k.colors;
        boolean active = active(item), frozen = locked(item);
        boolean wrap = area.w() < 618;
        boolean small = area.w() < 388;
        var bar = area.top(30);
        var controls = wrap ? area.below(32).top(28) : bar;
        var actions = controls.right(small ? 146 : 178);
        var summary = wrap ? bar : bar.before(actions.w() + 8);
        var quantity = summary.right(frozen ? 192 : 154);
        var title = summary.before(quantity.w() + 4);
        boolean oneLine = !wrap && !active;
        var info = oneLine ? title.right(Math.min(185, title.w() * 2 / 5))
                : controls.before(actions.w() + 4);
        var name = oneLine ? title.before(info.w() + 4) : title;
        k.root.child(display(item.target, item.iconStack, 24).pos(name.x(), name.y() + 3));
        k.hit(name.after(28), (w,h,over) -> {
            strong(item.displayName, 0, 0, w, h, 13, over ? p.accent : p.ink);
            if (over) k.tooltip(item.displayName + " " + HomeStatus.count(item.target, item.count));
        }, mouse -> { if (mouse == 0) host.showEntry(item); });
        var number = frozen ? quantity.before(102) : quantity.inset(30, 0);
        k.hit(number, (w,h,over) -> {
            String amount = HomeStatus.count(item.target, item.count);
            center(amount, 0, 0, w, h, 13, p.ink);
            if (over) k.tooltip(amount);
        }, null);
        if (frozen) k.button(quantity.right(100), zhEn("再合成一份", "New order"), Style.OUTLINE, () -> {
            var queue = ProductionQueue.get();
            var order = queue.findByEntryId(item.entryId);
            if (order != null) host.openQuantityPicker(item.target, item.iconStack, queue.recipeForRepeat(order));
        });
        else {
            String hint = OrderSheet.stepHint(TerminalCatalog.fluid(item.target));
            k.icon(quantity.left(30), Icon.MINUS, zhEn("减少数量 · ", "Decrease · ") + hint, () -> change(item, -1));
            k.icon(quantity.right(30), Icon.PLUS, zhEn("增加数量 · ", "Increase · ") + hint, () -> change(item, 1));
        }
        k.button(actions.cell(0,2,4), active || frozen ? zhEn("取消任务", "Cancel") : zhEn("移出队列", "Remove"),
                Style.DANGER, () -> host.cancelOrder(item));
        if (active && job != null && job.active) {
            k.button(actions.cell(1,2,4), job.isPausedOrSuspended() ? zhEn("继续合成", "Resume") : zhEn("暂停合成", "Pause"),
                    Style.OUTLINE, () -> {
                        if (tasks.isExecutingEntry(ProductionQueue.get().findByEntryId(item.entryId))
                                && tasks.getActiveJob() != null) host.showToast(tasks.togglePauseOrStopFromHotkey());
                        host.refreshView();
                    });
        } else if (!active) {
            boolean waiting = preview != null && preview.checking;
            String caption = tasks.terminalBusy() ? zhEn("排到下一项", "Craft next")
                    : frozen ? zhEn("继续合成", "Resume") : zhEn("开始合成", "Start");
            k.button(actions.cell(1,2,4), caption, tasks.terminalBusy() ? Icon.QUEUE_NEXT : Icon.PLAY,
                    Style.PRIMARY, null, waiting ? null : () -> host.startEntry(item));
        }
        var rest = area.below(wrap ? 64 : 34);
        if (active) {
            var status = rest.top(report != null && report.alert() ? 42 : 28);
            if (job != null && job.active && job.totalStages > 0 && status.w() >= 408) {
                progress(k, status.right(188));
                status = status.before(196);
            }
            currentMessage(k, status);
            rest = rest.below(status.h() + 4);
        } else {
            var plan = preview == null ? null : preview.plan;
            String msg = frozen ? zhEn("已暂停", "Paused")
                    : preview != null && preview.checking ? zhEn("检查中…", "Checking…")
                    : plan == null ? zhEn("待检查", "Not checked")
                    : plan.success && plan.stages.isEmpty() ? zhEn("可以合成", "Ready")
                    : plan.success ? zhEn("可以合成 · ", "Ready · ") + OrderTiming.estimate(plan.timeline(), false)
                    : OrderMaterials.issue(plan);
            k.hit(info, (w,h,over) -> {
                int ink = plan == null || plan.success || preview.checking ? p.muted
                        : OrderMaterials.status(plan, false) == OrderMaterials.Status.NO_DEVICE ? p.trmDanger() : p.trmWarn();
                text(msg, 0, 0, w, h, 12, ink);
                if (over && RtsTrueTypeFont.regular(12).width(msg) > w) k.tooltip(msg);
            }, null);
        }
        return rest;
    }

    private void preview(CommanderWidgets k, CommanderBounds area, QueueEntrySnapshot item, Preview view) {
        var plan = view.plan;
        var menu = area.top(26);
        var content = area.below(30);
        var tabs = new java.util.ArrayList<Detail>();
        if (view.tree()) tabs.add(Detail.TREE);
        if (!plan.stages.isEmpty()) tabs.add(Detail.STEPS);
        tabs.add(Detail.MATERIALS);
        var labels = tabs.stream().map(tab -> switch (tab) {
            case TREE -> zhEn("合成树", "Tree");
            case STEPS -> zhEn("步骤", "Steps");
            case MATERIALS -> zhEn("用料", "Materials");
        }).toArray(String[]::new);
        var icons = tabs.stream().map(tab -> switch (tab) {
            case TREE -> Icon.TREE;
            case STEPS -> Icon.STEPS;
            case MATERIALS -> Icon.MATERIALS;
        }).toArray(Icon[]::new);
        var available = view.tree() ? menu.before(64) : menu;
        var strip = available.left(94 * tabs.size());
        k.tabs(strip, labels, icons, Math.max(0, tabs.indexOf(detail)), i -> detail = tabs.get(i));
        var clock = available.after(strip.w() + 4);
        if (!plan.stages.isEmpty() && clock.w() >= 48) k.paint(clock, (w,h,over) -> {
            var timing = time(item, plan);
            String eta = w < 86 ? "≈" + OrderTiming.duration(timing.remainingTicks())
                    : OrderTiming.estimate(timing, active(item));
            text(eta, 0, 0, w, h, 11, k.colors.accent);
            if (over) k.tooltip(OrderTiming.summary(plan, timing, active(item)));
        });
        if (view.tree()) {
            k.icon(menu.right(28), Icon.EXPAND, zhEn("打开完整合成树", "Open full tree"), () -> host.showEntry(item));
            if (detail == Detail.TREE) {
                int pitch = UiDensity.current().line;
                k.icon(menu.right(60).left(28), Icon.FIT, zhEn("显示全图", "Fit to view"), host::fitQueueTree);
                int summary = plan.stages.size() <= 2 && plan.rootTree.children.size() <= 3
                        ? Math.min(Math.min(2, materials.size()), Math.max(0, (content.h() - 88) / pitch)) * pitch : 0;
                k.content(content.above(summary), (x,y,w,h,mx,my) -> host.drawQueueTree(view.row, plan, folded, view.checking, x,y,w,h,mx,my));
                if (summary > 0) materialRows(k, "preview_" + item.entryId, content.bottom(summary));
                return;
            }
        }
        var p = k.colors;
        if (detail == Detail.STEPS && !plan.stages.isEmpty()) {
            k.virtualList("steps_" + item.entryId, content, plan.stages.size(), UiDensity.current().line, 22,
                    i -> plan.stages.get(i).recipe.primaryOutput, null, (i,w,h,hover) -> {
                OrderTiming.drawStep(k, plan, time(item, plan), i, w, h, hover);
            }, null);
        } else {
            var lines = materials;
            if (lines.isEmpty()) k.paint(content.top(32), (w,h,over) ->
                    center(zhEn("暂无用料", "No materials"), 0, 0, w, h, 12, p.muted));
            else materialRows(k, "issues_" + item.entryId, content);
        }
    }

    private void materialRows(CommanderWidgets k, String id, CommanderBounds area) {
        var lines = materials;
        k.virtualList(id, area, lines.size(), UiDensity.current().line, 23, i -> lines.get(i).key(), null, (i,w,h,over) -> {
            var line = lines.get(i);
            var key = line.key();
            int ink = line.missing() > 0 ? k.colors.trmWarn() : k.colors.ink;
            String need = line.needed() > 0 ? zhEn("需 ", "Need ") + OrderMaterials.amount(key, line.needed())
                    : zhEn("合成 ", "Make ") + OrderMaterials.amount(key, line.making());
            String stock = zhEn("可用 ", "Have ") + OrderMaterials.amount(key, line.available());
            int chip = Math.min(w / 3, 118);
            text(key.displayName, 31, 0, w - chip * 2 - 32, h, 12, k.colors.ink);
            right(need, w - chip * 2, 0, chip - 3, h, 11, ink);
            right(stock, w - chip, 0, chip - 2, h, 11, ink);
            rect(0, h - 1, w, 1, 0, k.colors.trmHairline());
            if (over) k.tooltip(key.displayName + " · " + need + " · " + stock);
        }, null);
    }

    private void change(QueueEntrySnapshot item, int delta) {
        var current = ProductionQueue.get().findByEntryId(item.entryId);
        if (current == null || tasks.isQuantityLocked(current)) return;
        int amount = buttonStep(current.getCount(), delta, GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(),
                TerminalCatalog.fluid(item.target));
        host.changeCount(item, amount);
    }

    static int buttonStep(int current, int direction, boolean shift, boolean ctrl, boolean fluid) {
        return LiquidOverlays.QuantityMath.adjustment(current, Integer.signum(direction), shift, ctrl, fluid);
    }

    void progress(CommanderWidgets k, CommanderBounds bounds) {
        var p = k.colors;
        k.paint(bounds, (w, h, over) -> {
            if (job == null || !job.active || job.plan == null) return;
            var timing = time(active, job.plan);
            text(OrderTiming.estimate(timing, true), 0, 0, w - 82, h - 9, 11, p.muted);
            right(job.completedStages + " / " + job.totalStages, w - 82, 0, 82, h - 9, 12, p.ink);
            if (over) k.tooltip(zhEn("已完成的步骤 ", "Steps completed ") + job.completedStages + " / " + job.totalStages
                    + "\n" + OrderTiming.summary(job.plan, timing, true));
            rect(0, h - 7, w, 5, 2, p.border);
            if (job.totalStages > 0)
                rect(0, h - 7, (int) Math.min(w, (long) w * job.completedStages / job.totalStages), 5, 2, p.accent);
        });
    }

    private void locate() {
        var current = tasks.getActiveJob();
        var point = current == null ? null : current.getHighlightedTarget();
        if (point == null || WorldStation.isZeroWalkVirtualStorage(point)) {
            host.showToast(zhEn("这一步没有可以定位的机器", "No physical device for this step"));
            return;
        }
        var region = new Region(job.targetName, point.x, point.y, point.z, point.x, point.y, point.z);
        ProjectionRenderer.locate(Minecraft.getMinecraft(), "order" + point, region, true);
        host.requestAnimatedClose();
    }

    private void currentMessage(CommanderWidgets k, CommanderBounds bounds) {
        var p = k.colors;
        k.paint(bounds, (w, h, over) -> {
            boolean warning = report != null && report.alert();
            int ink = warning ? p.trmWarn() : p.ink;
            if (warning) rect(0, 0, w, h, 4, p.trmWarnSoft());
            String title = report == null ? "" : report.subtitle();
            if (title.isBlank()) title = job == null || job.currentStepText.isBlank()
                    ? zhEn("正在检查材料和设备", "Checking materials") : job.currentStepText;
            String detail = report == null ? "" : report.advice();
            if (detail.isBlank() && report != null && !title.equals(report.step())) detail = report.step();
            if (h >= 39 && !detail.isBlank()) {
                strong(title, 8, h / 2 - 20, w - 86, 21, 12, ink);
                text(detail, 8, h / 2, w - 86, 20, 11, p.muted);
            } else strong(title, 8, 0, w - 86, h, 12, ink);
            if (over) k.tooltip(title + (detail.isEmpty() ? "" : " · " + detail));
        });
        var button = bounds.right(76).inset(3, Math.max(0, (bounds.h() - 30) / 2));
        k.hit(button, (w, h, over) -> {
            if (tasks.getActiveJob() == null || tasks.getActiveJob().getHighlightedTarget() == null) return;
            if (over) rect(0, 0, w, h, 4, p.hover);
            center(zhEn("定位", "Locate"), 0, 0, w, h, 12, p.accent);
        }, mouse -> { if (mouse == 0 && tasks.getHighlightedTarget() != null) locate(); });
    }

    void home(CommanderWidgets k, HomeLayout layout) {
        var pending = orders.stream().filter(row -> !active(row)).toList();
        boolean progress = job != null && job.active;
        boolean running = active != null || progress;
        var card = layout.queueCard(pending.size(), running, progress);
        k.surface(card);
        var bounds = card.inset(CommanderBounds.GAP);
        var p = k.colors;
        var bar = bounds.top(32);
        k.hit(bar, (w,h,over) -> {
            RtsIcons.draw(Icon.LIST, 9, h / 2d, 16, p.accent);
            strong(zhEn("合成队列", "Craft queue"), 22,0,w - 48,h,13,over ? p.accent : p.ink);
            RtsIcons.draw(Icon.CHEVRON_RIGHT, w - 14, h / 2d, 15, over ? p.accent : p.muted);
        }, mouse -> { if (mouse == 0) host.openCraftingSubTab("queue"); });
        var b = bounds.below(HomeLayout.QUEUE_HEADER);
        if (pending.isEmpty() && !running) {
            empty(k, b);
            return;
        }
        if (running) {
            var item = active;
            var name = b.top(44);
            if (item != null) k.root.child(display(item.target, item.iconStack, 35).pos(name.x(), name.y() + 4));
            k.hit(item == null ? name : name.after(42), (w, h, over) -> {
                String label = item == null ? job.targetName : item.displayName;
                String count = item == null ? String.valueOf(job.targetCount) : HomeStatus.count(item.target, item.count);
                strong(label, 0, 0, w - 82, h, 15, over ? p.accent : p.ink);
                right(count, w - 82, 0, 82, h, 13, p.muted);
            }, button -> { if (item != null) open(item); });
            b = b.below(HomeLayout.ACTIVE_ORDER);
            if (progress && b.h() >= 86) {
                progress(k, b.top(HomeLayout.PROGRESS - CommanderBounds.TOOL_GAP));
                b = b.below(HomeLayout.PROGRESS);
            }
            int messageHeight = Math.min(HomeLayout.STATUS, b.h());
            currentMessage(k, b.top(messageHeight));
            b = b.below(messageHeight + CommanderBounds.TOOL_GAP);
        }
        if (b.h() >= UiDensity.current().order) orderRows(k, "home_orders", b, pending);
    }
}
