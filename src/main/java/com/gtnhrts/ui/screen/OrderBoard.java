package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CraftingUiApi.ActiveJobSnapshot;
import com.gtnhrts.api.ui.CraftingUiApi.QueueEntrySnapshot;
import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Queue rows keep their stable IDs. A refreshed list may never redirect a pending click to a different order. */
final class OrderBoard {
    static final int TILE_WIDTH = 84, TILE_HEIGHT = 62;
    enum State {
        RUN(Icon.PLAY, "进行中", "Running"), QUEUED(Icon.CLOCK, "排队", "Queued"),
        PAUSED(Icon.PAUSE, "已暂停", "Paused"), WAIT(Icon.CLOCK, "等待", "Waiting"),
        SUPPLIES(Icon.WARNING, "缺料", "Missing materials"), PATTERN(Icon.PATTERN, "缺少样板", "Missing pattern"),
        STATION(Icon.ERROR, "缺设备", "Missing station"), BLOCKED(Icon.WARNING, "异常", "Blocked");

        final Icon icon;
        private final String zh, en;
        State(Icon icon, String zh, String en) { this.icon = icon; this.zh = zh; this.en = en; }
        String label() { return zhEn(zh, en); }
        boolean issue() { return this != QUEUED && this != RUN; }
        boolean fault() { return this == BLOCKED || this == STATION || this == SUPPLIES || this == PATTERN; }
        int ink(RtsTheme.Palette p) {
            return switch (this) {
                case RUN -> p.accent;
                case QUEUED -> p.muted;
                case PAUSED, WAIT, SUPPLIES, PATTERN -> p.trmWarn();
                default -> p.trmDanger();
            };
        }
    }

    private record RowKey(String id, ItemKey output, int count, boolean selected, State state, boolean executing, ProductionPlan plan) {}
    private record Model(List<RowKey> rows, boolean paused, boolean running, boolean working,
                         boolean busy, ProductionPlan activePlan) {}
    private final LiquidCommanderScreen host;
    private final CraftingUiApi crafting = CraftingUiApi.get();
    private final TaskManager tasks = TaskManager.get();
    private List<QueueEntrySnapshot> orders = List.of();
    private ActiveJobSnapshot job;
    private TaskReport report;
    private QueueEntrySnapshot active;
    private boolean issuesOnly, showHistory;
    private MovementPanel movements;
    private final VirtualGrid.Position shortcutScroll = new VirtualGrid.Position();
    private static final java.time.format.DateTimeFormatter HISTORY_TIME =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm");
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
        for (var item : orders) {
            var row = ProductionQueue.get().findByEntryId(item.entryId);
            boolean executing = tasks.foreground(row);
            if (executing) active = item;
            var plan = item.lastPlan;
            boolean stale = plan != null && !plan.success && (crafting.showingPreviousSnapshot() || crafting.showPreviewLoading(plan));
            var background = executing ? null : tasks.jobFor(row);
            var state = state(executing, tasks.isQuantityLocked(row), job, report, stale ? null : plan);
            if (tasks.userPaused(item.entryId)) state = State.PAUSED;
            else if (!tasks.heldReason(item.entryId).isBlank()) state = problem(plan);
            else if (background != null) state = job != null && job.isPausedOrSuspended() ? State.PAUSED
                    : background.taskReport().alert() || background.getRunningMachineCount() == 0 ? State.WAIT : State.RUN;
            else if (tasks.plannedForQueue(item.entryId)) state = State.QUEUED;
            if (!executing && (plan == null || !plan.success) && state != State.PAUSED
                    && ServerUtilitiesClaims.checkingStations()) state = State.WAIT;
            states.put(item.entryId, state);
            if (state.fault()) problems.add(item);
            keys.add(new RowKey(item.entryId, item.displayTarget, item.count, item.selected, state, executing, plan));
        }
        issues = problems;
        if (issues.isEmpty()) issuesOnly = false;
        model = new Model(keys, job != null && job.isPausedOrSuspended(), tasks.isRunningQueue(), job != null && job.active,
                tasks.terminalBusy(), job == null ? null : job.plan);
    }

    Object layoutKey() {
        if (movements != null) return movements.key();
        var queue = ProductionQueue.get();
        return List.of(model, issuesOnly, showHistory, queue.history().rows(), queue.manualPinsRevision());
    }

    private void showMovements(LiquidWidgets ui, String order) {
        movements = new MovementPanel(host);
        movements.open(ui, order);
    }

    boolean back() {
        if (movements != null) {
            movements = null;
            host.refreshView();
            return true;
        }
        if (!showHistory) return false;
        showHistory = false;
        host.refreshView();
        return true;
    }

    int faultCount() {
        return issues.size();
    }

    static QueueEntrySnapshot initialOrder(List<QueueEntrySnapshot> visible, QueueEntrySnapshot active) {
        if (visible.isEmpty()) return null;
        if (active != null && visible.contains(active)) return active;
        for (var item : visible) if (item.selected) return item;
        return visible.get(0);
    }

    private boolean active(QueueEntrySnapshot item) { return item != null && active != null && item.entryId.equals(active.entryId); }
    static State state(boolean executing, boolean locked, ActiveJobSnapshot job, TaskReport report, ProductionPlan plan) {
        if (executing) {
            if ((job != null && job.isPausedOrSuspended()) || (report != null && report.state() == TaskReport.State.PAUSED))
                return State.PAUSED;
            if (report != null && report.stopped()) return problem(plan);
            if (report != null && report.alert()) return State.WAIT;
            return State.RUN;
        }
        if (locked) return State.PAUSED;
        return plan == null || plan.success ? State.QUEUED : problem(plan);
    }

    private static State problem(ProductionPlan plan) {
        if (plan == null || plan.success) return State.BLOCKED;
        if (!plan.routeStationShortfalls.isBlank()) return State.STATION;
        if (plan.hasMissingPattern()) return State.PATTERN;
        if (plan.missing.stream().anyMatch(ProductionPlan.MissingRequirement::unavailablePin)) return State.BLOCKED;
        return plan.missing.stream().anyMatch(g -> g.item != null && g.missingCount > 0) ? State.SUPPLIES : State.BLOCKED;
    }

    private ProductionTimeline time(QueueEntrySnapshot item, ProductionPlan plan) {
        return OrderTiming.timeline(plan);
    }

    private ProductionPlan timedPlan(QueueEntrySnapshot item) {
        var running = tasks.jobFor(ProductionQueue.get().findByEntryId(item.entryId));
        if (running != null) return running.getPlan();
        boolean live = active(item) && job != null && job.active;
        var plan = live ? job.plan : item.lastPlan;
        if (plan == null || !plan.success || plan.stages.isEmpty()) return null;
        return live || matchesOrder(item, plan) && item.count == plan.targetCount ? plan : null;
    }

    private static boolean matchesOrder(QueueEntrySnapshot item, ProductionPlan plan) {
        return item.target.equals(plan.target) || item.displayTarget.equals(plan.target);
    }

    private String timingTip(QueueEntrySnapshot item) {
        var plan = timedPlan(item);
        String detail = plan == null ? "" : "\n" + OrderTiming.summary(plan, time(item, plan), active(item));
        // Compact layouts may have no room for a separate total in the header.
        return orders.size() > 1 ? detail + "\n" + queueTime().label() : detail;
    }

    private record QueueTime(long total, boolean partial) {
        String label() {
            return zhEn("合计 ", "Total ") + OrderTiming.queue(total, partial, false);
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

    private static String product(QueueEntrySnapshot item) {
        return RecipeLabels.name(item.displayTarget, item.displayIconStack) + QueuePanel.kitSuffix(!item.kitTargets.isEmpty());
    }

    private void paintOrder(CommanderWidgets k, QueueEntrySnapshot item, State state, int w, int h, boolean over) {
        var p = k.colors;
        int ink = state.ink(p);
        int half = h / 2, start = 34;
        String amount = HomeStatus.queueCount(item.target, item.count);
        strong(product(item), start, 0, w - start - 5, half, 13, p.ink);
        RtsIcons.draw(state.icon, start + 6, half + (h - half) / 2d, 12, ink);
        String description = state.label();
        if (state == State.PAUSED && item.lastPlan != null) {
            var saved = tasks.orderProgress(item.lastPlan);
            if (saved != null) description += zhEn(" · 已完成 ", " · Done ") + saved.doneCount()
                    + "/" + item.lastPlan.stages.size() + zhEn(" 道工序", " steps");
        }
        var background = tasks.jobFor(ProductionQueue.get().findByEntryId(item.entryId));
        if (background != null && !active(item) && state != State.PAUSED) {
            var progress = background.taskReport();
            description += " · " + (progress.alert() ? progress.reason() : background.getCurrentStepText());
        }
        if (state == State.QUEUED) {
            var plan = timedPlan(item);
            if (plan != null) {
                description += " · " + OrderTiming.estimate(time(item, plan), false);
                String machine = OrderTiming.productMachine(plan);
                if (!machine.isBlank()) description += " · " + machine;
            }
        }
        text(description, start + 16, half - 1, w - start - 20, h - half, 11, ink);
        String reason = tasks.heldReason(item.entryId);
        if (over) k.tooltip(product(item) + " " + amount + "\n" + description + timingTip(item) + QueuePanel.kitDetail(item.kitTargets, item.count)
                + (reason.isBlank() ? "" : "\n" + reason)
                + zhEn("\n左键查看合成树 · 右键管理任务", "\nLeft-click for the crafting tree · Right-click to manage"));
    }

    private static int quantityWidth(QueueEntrySnapshot item, int room) {
        int needed = (int) Math.ceil(RtsTrueTypeFont.bold(12).width(HomeStatus.queueCount(item.target, item.count)));
        return Math.min(Math.max(40, room / 3), Math.max(56, needed + 26));
    }

    private String revealOrder;

    void revealSelectedOrder() {
        var selected = ProductionQueue.get().getSelectedEntry();
        revealOrder = selected == null ? null : selected.entryId;
    }

    private ItemKey machine(QueueEntrySnapshot item) {
        return states.get(item.entryId) == State.STATION ? RecipeStations.missing(item.lastPlan) : null;
    }

    private void plus(CommanderWidgets k, ItemKey machine, int right, int h, boolean over) {
        if (machine == null) return;
        RtsIcons.draw(Icon.PLUS, right - 12, h / 2d, 17, over ? k.colors.trmOk() : k.colors.accent);
        if (over) k.tooltip(RecipeStations.hint(machine));
    }

    static boolean cancelAt(int x, int width, int size, int mouse, Runnable cancel) {
        if (mouse != 0 || x < width - size || x >= width) return false;
        cancel.run();
        return true;
    }

    private boolean mayStart(QueueEntrySnapshot item) {
        var row = ProductionQueue.get().findByEntryId(item.entryId);
        return row != null && (!tasks.isExecutingEntry(row) || paused(item));
    }

    private boolean paused(QueueEntrySnapshot item) {
        if (tasks.userPaused(item.entryId)) return true;
        var current = tasks.getActiveJob();
        return current != null && current.isUserPaused() && tasks.foreground(ProductionQueue.get().findByEntryId(item.entryId));
    }

    private void playButton(CommanderWidgets k, QueueEntrySnapshot item, int x, int size, int h, boolean hover) {
        boolean enabled = mayStart(item);
        var p = k.colors;
        String label = !enabled ? states.getOrDefault(item.entryId, State.RUN).label() : paused(item)
                ? zhEn("继续", "Resume") : zhEn("开始", "Start");
        int ink = enabled ? hover ? p.onAccent() : p.trmAccentText() : p.muted;
        if (enabled) rect(x + 2, h / 2 - 13, size - 4, 26, 6, hover ? p.accent : p.accentSoft());
        boolean named = size >= 60;
        boolean symbol = !named || RtsTrueTypeFont.bold(12).width(label) <= size - 30;
        if (symbol) RtsIcons.draw(enabled ? Icon.PLAY : Icon.CLOCK, x + (named ? 15 : size / 2d), h / 2d, 15, ink);
        int pad = symbol ? 23 : 4;
        if (named) center(label, x + pad, 0, size - pad - 4, h, 12, ink);
        if (hover) k.tooltip(label + " · " + product(item));
    }

    private void orderRows(CommanderWidgets k, String id, CommanderBounds area, List<QueueEntrySnapshot> items) {
        var p = k.colors;
        int width = area.w() - VIRTUAL_GUTTER;
        int arrow = QueuePanel.arrowWidth(width);
        int play = width - QueuePanel.startWidth(width);
        int right = play - 3 * arrow;
        int origin = k.window.x() + area.x();
        int pitch = HomeLayout.pendingPitch();
        if (revealOrder != null) {
            for (int i = 0; i < items.size(); i++) {
                if (revealOrder.equals(items.get(i).entryId)) {
                    k.ui.setScrollOffset(id, Math.max(0, i * pitch - (area.h() - pitch) / 2));
                    revealOrder = null;
                    break;
                }
            }
        }
        k.virtualList(id, area, items.size(), pitch, 22, i -> items.get(i).displayTarget,
                i -> items.get(i).displayIconStack, (i,w,h,over) -> {
            var item = items.get(i);
            int x = host.pointerX() - origin;
            var q = ProductionQueue.get();
            int at = q.indexOfEntryId(item.entryId);
            if (over || item.selected) rect(0, 0, w, h - 1, 4, over ? p.hover : p.accentSoft());
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            int amount = right - quantityWidth(item, right);
            var machine = machine(item);
            int end = machine == null ? amount : amount - 24;
            paintOrder(k, item, states.getOrDefault(item.entryId, State.QUEUED), end, h, over && x < end);
            plus(k, machine, amount, h, over && x >= end && x < amount);
            boolean editable = at >= 0 && !q.getEntries().get(at).isToolUpgrade();
            quantity(k, item, amount, right - amount, h, editable, over && x >= amount && x < right);
            RtsIcons.draw(Icon.TRASH, play - arrow / 2d, h / 2d, 15, p.trmDanger());
            if (over && x >= play - arrow && x < play) k.tooltip(zhEn("取消任务", "Cancel order"));
            playButton(k, item, play, width - play, h, over && x >= play);
            for (int side = 0; side < 2; side++) {
                int start = right + arrow * side;
                boolean hover = over && x >= start && x < start + arrow;
                boolean up = side == 0;
                boolean enabled = q.canMoveEntry(at, at + (up ? -1 : 1));
                if (hover && enabled) rect(start + 1, h / 2 - 12, arrow - 2, 24, 6, p.accentSoft());
                RtsIcons.draw(up ? Icon.CHEVRON_UP : Icon.CHEVRON_DOWN, start + arrow / 2d, h / 2d, 16,
                        !enabled ? RtsTheme.withAlpha(p.muted, .32f) : hover ? p.accent : p.muted);
                if (hover && enabled) k.tooltip(up ? zhEn("上移一位", "Move up") : zhEn("下移一位", "Move down"));
            }
        }, (i, mouse) -> {
            var item = items.get(i);
            int x = host.pointerX() - origin;
            int amount = right - quantityWidth(item, right);
            var machine = machine(item);
            if (x >= play && mouse == 0) {
                if (x < width && mayStart(item)) host.startEntry(item);
                return;
            }
            if (cancelAt(x, play, arrow, mouse, () -> host.cancelOrder(item))) return;
            if (mouse == 0 && machine != null && x >= amount - 24 && x < amount) host.openMachine(machine);
            else if (mouse != 0 || x < amount) orderClick(k.ui, item, mouse);
            else if (x < right) host.editQueueEntryQuantity(item);
            else {
                int delta = x < right + arrow ? -1 : 1;
                if (crafting.moveQueueEntry(item.entryId, delta)) {
                    int y = (i + delta) * pitch;
                    int offset = k.ui.getScrollOffset(id);
                    if (y < offset) k.ui.setScrollOffset(id, Math.max(0, y));
                    else if (y + pitch > offset + area.h()) k.ui.setScrollOffset(id, y + pitch - area.h());
                    host.refreshView();
                }
            }
        });
    }

    private void quantity(CommanderWidgets k, QueueEntrySnapshot item, int x, int w, int h, boolean editable, boolean over) {
        var p = k.colors;
        String count = HomeStatus.queueCount(item.target, item.count);
        if (editable) {
            rect(x, h / 2 - 12, w - 2, 24, 6, over ? p.accentSoft() : p.trmSegTrack());
            RtsIcons.draw(Icon.EDIT, x + w - 12, h / 2d, 12, over ? p.accent : p.muted);
            if (over) k.tooltip(zhEn("修改合成总量 · 已投料的批次会收完", "Change total · collect already loaded batches"));
        }
        center(count, x + 2, 0, w - (editable ? 21 : 4), h, 12, over && editable ? p.accent : p.ink);
    }

    private void orderClick(LiquidWidgets ui, QueueEntrySnapshot item, int mouse) {
        if (item == null) return;
        if (mouse == 0) host.showEntry(item);
        else if (mouse == 1) openHomeOrderMenu(ui, item);
    }

    private void openHomeOrderMenu(LiquidWidgets ui, QueueEntrySnapshot item) {
        var queue = ProductionQueue.get();
        int index = queue.indexOfEntryId(item.entryId);
        if (index < 0) {
            host.refreshView();
            return;
        }
        var row = queue.getEntries().get(index);
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        options.add(LiquidWidgets.MenuOption.action(MovementPanel.title(), Icon.ROUTE, false,
                () -> showMovements(ui, item.entryId)));
        boolean isLocked = tasks.isQuantityLocked(row);
        var delivery = tasks.pendingDelivery(row.entryId);
        if (delivery != null) options.add(LiquidWidgets.MenuOption.action(zhEn("已手动收货，按当前库存继续",
                "Collected manually, resume from stock"), Icon.CHECK, false, () -> host.confirmDelivery(delivery)));
        var currentJob = tasks.getActiveJob();
        if (tasks.userPaused(row.entryId) && !tasks.foreground(row)) {
            options.add(LiquidWidgets.MenuOption.action(zhEn("继续合成", "Resume"), Icon.PLAY, false,
                    () -> { ui.closePopup(); host.startEntry(item); }));
        } else if (tasks.foreground(row) && currentJob != null) {
            boolean paused = currentJob.isPausedOrSuspended();
            options.add(LiquidWidgets.MenuOption.action(
                    paused ? zhEn("继续合成", "Resume") : zhEn("暂停合成", "Pause"),
                    paused ? Icon.PLAY : Icon.PAUSE, false, () -> {
                        ui.closePopup();
                        if (tasks.getActiveJob() == currentJob && tasks.isExecutingEntry(row)
                                && currentJob.isPausedOrSuspended() == paused) host.showToast(tasks.togglePauseOrStopFromHotkey());
                        host.refreshView();
                    }));
        }
        if (!row.isToolUpgrade()) {
            options.add(LiquidWidgets.MenuOption.action(zhEn("修改总量", "Edit total"), Icon.EDIT, false,
                    () -> { ui.closePopup(); host.editQueueEntryQuantity(item); }));
        }
        if (!isLocked) {
            if (queue.canMoveEntry(index, index - 1))
                options.add(LiquidWidgets.MenuOption.action(zhEn("置顶", "Move to top"), Icon.CHEVRON_UP, false,
                        () -> moveToEdge(ui, item, true)));
            if (queue.canMoveEntry(index, index + 1))
                options.add(LiquidWidgets.MenuOption.action(zhEn("置底", "Move to bottom"), Icon.CHEVRON_DOWN, false,
                        () -> moveToEdge(ui, item, false)));
        }
        options.add(new LiquidWidgets.MenuOption(
                isLocked ? zhEn("取消任务", "Cancel order") : zhEn("移除", "Remove"),
                "", Icon.TRASH, false, !options.isEmpty(), true, () -> { ui.closePopup(); host.cancelOrder(item); }));
        ui.openPointerMenu("home_order_menu",
                product(item) + "  " + HomeStatus.count(item.target, row.getCount()), options);
    }

    private void moveToEdge(LiquidWidgets ui, QueueEntrySnapshot item, boolean first) {
        ui.closePopup();
        if (crafting.moveQueueEntryToEdge(item.entryId, first)) {
            ui.setScrollOffset(issuesOnly ? "home_issues" : "home_orders", first ? 0 : orders.size() * UiDensity.current().order);
            host.refreshView();
        }
    }

    private List<QueueEntrySnapshot> visible() { return issuesOnly ? issues : orders; }

    // Keep the count legible when the translated filter title no longer fits beside the icon.
    static String filterCaption(String title, int count, int width, int font) {
        String full = title + " " + count;
        return RtsTrueTypeFont.bold(font).width(full) <= width ? full : Integer.toString(count);
    }

    void openIssues() {
        host.openCraftingSubTab("queue");
        filter(!issues.isEmpty());
    }

    void clearIssueFilter() {
        movements = null;
        showHistory = false;
        filter(false);
    }

    private void filter(boolean issues) {
        if (issuesOnly == issues) return;
        issuesOnly = issues;
        host.refreshView();
    }

    void empty(CommanderWidgets k, CommanderBounds space) {
        int action = Math.min(120, space.w() / 2);
        var line = space.top(space.h() / 2 + 16).bottom(32);
        k.paint(line.before(action + 6), (w, h, over) ->
                text(zhEn("还没有合成任务", "No orders yet"), 4, 0, w - 6, h, 13, k.colors.muted));
        k.button(line.right(action), zhEn("选择样板", "Choose pattern"), Icon.QUEUE_ADD, Style.OUTLINE,
                null, host::findPattern);
    }

    static int buttonStep(int current, int direction, boolean shift, boolean ctrl, boolean fluid) {
        return LiquidOverlays.QuantityMath.adjustment(current, Integer.signum(direction), shift, ctrl, fluid);
    }

    void progress(CommanderWidgets k, CommanderBounds bounds) {
        var p = k.colors;
        k.paint(bounds, (w, h, over) -> {
            if (job == null || !job.active || job.plan == null) return;
            var timing = time(active, job.plan);
            String count = timing.doneCount() + "/" + job.totalStages;
            int width = w >= 206 ? 92 : 45;
            var live = tasks.getActiveJob();
            String step = live == null ? "" : live.currentStageDescription();
            if (step.isBlank() && report != null) step = report.step();
            if (step.isBlank()) step = job.currentStepText;
            text(step, 0, 0, w - width, h - 7, 11, p.ink);
            right((w >= 206 ? count + " · " : "") + timing.workPercent() + "%", w - width, 0, width, h - 9, 12, p.ink);
            if (over) k.tooltip(step + "\n" + zhEn("已完成的步骤 ", "Steps completed ") + count
                    + "\n" + OrderTiming.summary(job.plan, timing, true));
            CommanderSkin.progressBar(p, 0, h - 6, w, 4, timing.workPercent() / 100d, p.accent, !job.isPausedOrSuspended());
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
        k.hit(bounds, (w, h, over) -> {
            boolean warning = report != null && report.alert();
            int ink = warning ? p.trmWarn() : p.ink;
            if (warning) rect(0, 0, w, h, 4, p.trmWarnSoft());
            String detail = report == null ? "" : report.subtitle();
            String title = detail;
            if (warning) {
                var issue = active == null ? null : states.get(active.entryId);
                title = issue != null && issue.fault() && issue != State.BLOCKED
                        ? issue.label() : report.state().label();
            }
            if (title.isBlank()) title = job == null || job.currentStepText.isBlank()
                    ? zhEn("检查中", "Checking") : job.currentStepText;
            boolean locate = canLocate();
            text(title, 6, 0, w - (locate ? 58 : 12), h, 11, ink);
            if (locate) {
                if (over && host.pointerX() >= k.window.x() + bounds.right() - 50)
                    rect(w - 50, 0, 50, h, 4, p.hover);
                center(zhEn("定位", "Locate"), w - 50, 0, 50, h, 11, p.accent);
            }
            if (over && !detail.isBlank()) k.tooltip(detail);
        }, mouse -> {
            if (mouse == 0 && canLocate() && host.pointerX() >= k.window.x() + bounds.right() - 50) locate();
            else orderClick(k.ui, active, mouse);
        });
    }

    private boolean canLocate() {
        var current = tasks.getActiveJob();
        var point = current == null ? null : current.getHighlightedTarget();
        return point != null && !WorldStation.isZeroWalkVirtualStorage(point);
    }

    void overview(CommanderWidgets k, boolean listOnly, boolean recoverable, String summary, Runnable more) {
        if (movements != null) {
            movements.build(k, this::back);
            return;
        }
        var layout = HomeLayout.fit(k.body, recoverable);
        if (recoverable) {
            var banner = layout.recovery();
            var delivery = tasks.pendingDelivery(null);
            if (delivery != null) k.button(banner.before(146).right(74), zhEn("确认收货", "Collected"),
                    Style.OUTLINE, () -> host.confirmDelivery(delivery));
            k.paint(banner.before(delivery == null ? 146 : 224), (w, h, hover) -> {
                String msg = summary == null || summary.isBlank() ? zhEn("上次合成还没结束", "Unfinished order")
                        : zhEn("上次合成还剩 ", "Remaining · ") + summary;
                text(msg, 0, 0, w, h, 13, k.colors.trmWarn());
                if (hover) k.tooltip(msg);
            });
            k.button(banner.before(78).right(64), zhEn("放弃", "Discard"), Style.DANGER, host::discardRecovery);
            k.button(banner.right(74), zhEn("继续", "Resume"), Style.OUTLINE, host::resumeJob);
        }
        var shown = visible();
        var pending = shown.stream().filter(row -> !active(row)).toList();
        boolean running = issuesOnly ? active != null && shown.contains(active)
                : active != null || job != null && job.active;
        var area = listOnly ? k.body.below(layout.queue().y() - k.body.y()) : layout.queue();
        home(k, area, pending, running, running && job != null && job.active);
        if (listOnly) return;

        var history = ProductionQueue.get().history();
        if (showHistory) {
            k.surface(layout.side());
            history(k, layout.side().inset(HomeLayout.PAD).below(HomeLayout.TABS), history.rows());
        } else {
            int lineWidth = layout.side().inset(HomeLayout.PAD).w() - VIRTUAL_GUTTER;
            var recent = history.completed().stream().map(RecentCraft::measure).toList();
            var lines = HomeLayout.recentLines(recent, lineWidth, RecentCraft::width);
            var patterns = SavedPattern.all().stream()
                    .filter(p -> p.item != null && p.output != null && !p.paused()).toList();
            int pitch = HomeLayout.quickPitch();
            int columns = VirtualGrid.columns(layout.side().inset(HomeLayout.PAD), pitch);
            var cards = layout.arrange(lines.size(), (patterns.size() + columns - 1) / columns);
            k.surface(cards.recent());
            recentCrafts(k, cards.recent().inset(HomeLayout.PAD).below(HomeLayout.TABS), lines);
            if (cards.shortcuts().h() > 0) shortcuts(k, cards.shortcuts(), pitch, patterns);
        }
        var tabs = layout.tabs();
        k.tabs(tabs.before(34).left(244), new String[]{zhEn("最近合成", "Recent crafts"),
                        zhEn("合成记录", "History") + " " + history.rows().size()},
                new Icon[]{Icon.CLOCK, Icon.LIST}, showHistory ? 1 : 0, index -> {
                    if (index == 0) back();
                    else openHistory();
                });
        k.icon(tabs.right(30), Icon.MORE, zhEn("更多操作", "More actions"), more);
    }

    private void shortcuts(CommanderWidgets k, CommanderBounds card, int pitch, List<SavedPattern> patterns) {
        k.surface(card);
        var bounds = card.inset(HomeLayout.PAD);
        var bar = bounds.top(HomeLayout.HEADER);
        int button = bar.w() < 220 ? 30 : 100;
        String all = zhEn("全部样板", "Patterns");
        k.title(bar.before(button + 6), zhEn("快速下单", "Quick order") + "  " + patterns.size(), Icon.QUEUE_ADD);
        k.button(bar.right(button).above(2), button == 30 ? "" : all, Icon.PATTERN, Style.OUTLINE, all, host::findPattern);
        var area = bounds.below(HomeLayout.HEADER);
        k.root.child(VirtualGrid.items(k, area, patterns, shortcutScroll, pitch, pitch, pitch - 6, 3, 3,
                (icon, saved) -> icon.show(saved.output, key -> saved.icon), (saved, w, h, over) -> {
                    inventorySlot(k.colors, 1, 1, w - 2, h - 2, over, false);
                    if (over) k.tooltip(saved.displayName() + "\n" + saved.description()
                            + zhEn("\n点击选择合成数量", "\nClick to choose quantity"));
                }, (saved, mouse) -> {
                    if (mouse == 0) host.orderPattern(saved);
                }));
    }

    static String historyMethod(ProductionHistory.Row row) {
        String id = row.machineId();
        String machine = id.isBlank() ? "" : com.gtnhrts.client.RtsI18n.machineName(id);
        if (machine.equals(id)) machine = "";
        int steps = row.plannedSteps();
        if (steps <= 0) return machine;
        String total = steps + zhEn(" 步", steps == 1 ? " step" : " steps");
        return machine.isBlank() ? total : machine + " · " + total;
    }

    private void history(CommanderWidgets k, CommanderBounds area, List<ProductionHistory.Row> rows) {
        var p = k.colors;
        if (rows.isEmpty()) {
            k.paint(area, (w,h,over) -> center(zhEn("还没有合成记录", "No past orders"), 0,0,w,h,13,p.muted));
            return;
        }
        int rowWidth = area.w() - VIRTUAL_GUTTER;
        int actionWidth = rowWidth < 222 ? 32 : com.gtnhrts.client.RtsI18n.isChinese() ? 76 : 86;
        int actionLeft = rowWidth - actionWidth;
        int pitch = HomeLayout.historyPitch(area.w());
        var methods = rows.stream().map(OrderBoard::historyMethod).toList();
        k.virtualList("home_craft_history", area, rows.size(), pitch, 22,
                i -> rows.get(i).target(), i -> ItemKeyAdapter.toStack(rows.get(i).target()), (i,w,h,over) -> {
            var row = rows.get(i);
            if (over) rect(0, 0, w, h - 1, 3, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            String name = RecipeLabels.name(row.target()) + QueuePanel.kitSuffix(row.isKit());
            String amount = HomeStatus.queueCount(row.target(), row.count());
            int half = h / 2;
            String status = switch (row.result()) {
                case COMPLETED -> zhEn("已完成", "Completed");
                case CANCELLED -> zhEn("已取消", "Cancelled");
                case FAILED -> zhEn("未完成", "Failed");
            };
            String stamp = HISTORY_TIME.format(java.time.Instant.ofEpochMilli(row.time()).atZone(java.time.ZoneId.systemDefault()));
            boolean retained = ProductionQueue.get().findByEntryId(row.entryId()) != null;
            String action = retained ? zhEn("查看原单", "View order") : zhEn("再下一单", "Reorder");
            int inkStatus = switch (row.result()) {
                case COMPLETED -> p.trmOk();
                case FAILED -> p.trmDanger();
                case CANCELLED -> p.muted;
            };
            int amountW = Math.min(actionLeft / 3, (int) Math.ceil(RtsTrueTypeFont.bold(11).width(amount)) + 8);
            int statusW = com.gtnhrts.client.RtsI18n.isChinese() ? 46 : 69;
            String method = methods.get(i);
            int nameEnd = 33 + (int) Math.ceil(RtsTrueTypeFont.bold(12).width(name));
            if (area.w() >= 400) {
                int stampX = actionLeft - 82, statusX = stampX - statusW;
                int amountX = Math.min(nameEnd + 2, statusX - amountW - 4);
                strong(name, 33, 0, amountX - 33, h, 12, p.ink);
                right(amount, amountX, 0, amountW, h, 11, p.ink);
                int methodX = Math.max(amountX + amountW + 14, (statusX + 33) / 2);
                if (!method.isEmpty() && statusX - methodX >= 62)
                    text(method, methodX, 0, statusX - methodX - 4, h, 11, p.muted);
                center(status, statusX, 0, statusW, h, 11, inkStatus);
                text(stamp, stampX, 0, 80, h, 11, p.muted);
            } else {
                int amountX = Math.min(nameEnd + 2, actionLeft - amountW - 4);
                strong(name, 33, 0, amountX - 33, half, 12, p.ink);
                right(amount, amountX, 0, amountW, half, 11, p.ink);
                text(status + " · " + stamp, 33, half - 1, actionLeft - 36, h - half, 11, inkStatus);
            }
            boolean onButton = over && host.pointerX() >= k.window.x() + area.x() + actionLeft;
            int ink = onButton ? p.onAccent() : p.trmAccentText();
            rect(actionLeft, half - 13, actionWidth - 2, 26, 6, onButton ? p.accent : p.accentSoft());
            RtsIcons.draw(retained ? Icon.TREE : Icon.QUEUE_ADD, actionLeft + (actionWidth < 40 ? 15 : 12), half, 15, ink);
            if (actionWidth >= 40) center(action, actionLeft + 20, 0, actionWidth - 23, h, 11, ink);
            if (over) k.tooltip(name + " " + amount + " · " + status + " · " + stamp + "\n"
                    + (method.isEmpty() ? "" : method + "\n")
                    + (onButton ? action : zhEn("查看合成树", "View craft tree")) + zhEn(" · 右键管理记录", " · Right-click to manage"));
        }, (i, mouse) -> {
            var row = rows.get(i);
            if (mouse == 0) revisit(row, host.pointerX() >= k.window.x() + area.x() + actionLeft);
            else if (mouse == 1) historyMenu(k, row);
        });
    }

    private record RecentCraft(ProductionHistory.Row row, String name, String amount, int amountWidth, int width) {
        static RecentCraft measure(ProductionHistory.Row row) {
            String name = RecipeLabels.name(row.target()) + QueuePanel.kitSuffix(row.isKit());
            String amount = HomeStatus.count(row.target(), row.count());
            var font = RtsTrueTypeFont.bold(12);
            int amountWidth = (int) Math.ceil(font.width(amount)) + 1;
            int width = 28 + (int) Math.ceil(font.width(name)) + 1 + 4 + amountWidth + 8;
            return new RecentCraft(row, name, amount, amountWidth, width);
        }
    }

    private void recentCrafts(CommanderWidgets k, CommanderBounds area, List<List<RecentCraft>> lines) {
        int pitch = HomeLayout.recentPitch();
        int width = area.w() - VIRTUAL_GUTTER;
        k.list("home_recent", area, lines.size(), index -> {
            var line = Flow.row().size(width, pitch).childPadding(0);
            for (var item : lines.get(index)) {
                var icon = new InventoryGrid.CellIcon(20);
                icon.show(item.row.target(), ItemKeyAdapter::toStack);
                var button = k.action(Math.min(width, item.width), pitch, (w, h, over) -> {
                    if (over) {
                        rect(0, 0, w - 2, h, 4, k.colors.hover);
                        icon.hover(k.ui);
                        if (w < item.width) k.tooltip(item.name + " " + item.amount);
                    }
                    int amountX = w - item.amountWidth - 8;
                    strong(item.name, 28, 0, amountX - 32, h, 12, over ? k.colors.accent : k.colors.ink);
                    strong(item.amount, amountX, 0, item.amountWidth, h, 12, k.colors.ink);
                }, mouse -> {
                    if (mouse == 0) revisit(item.row, false);
                    else if (mouse == 1) historyMenu(k, item.row);
                });
                line.child(button.child(icon.pos(3, (pitch - 20) / 2)));
            }
            return line;
        });
    }

    private void historyMenu(CommanderWidgets k, ProductionHistory.Row row) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        options.add(LiquidWidgets.MenuOption.action(MovementPanel.title(), Icon.ROUTE, false,
                () -> showMovements(k.ui, row.entryId())));
        if (!showHistory) options.add(LiquidWidgets.MenuOption.action(
                zhEn("再下一单", "Reorder"), Icon.QUEUE_ADD, false, () -> {
                    k.ui.closePopup();
                    revisit(row, true);
                }));
        options.add(LiquidWidgets.MenuOption.action(
                zhEn("删除这条记录", "Delete history entry"), Icon.TRASH, !showHistory, () -> {
                    k.ui.closePopup();
                    var queue = ProductionQueue.get();
                    queue.history().forget(row);
                    queue.flushQueue();
                    host.refreshView();
                }));
        k.ui.openPointerMenu("order_history_actions", RecipeLabels.name(row.target()), options);
    }

    void openHistory() {
        showHistory = true;
        host.refreshView();
    }

    void revisit(ProductionHistory.Row row, boolean repeat) {
        var queue = ProductionQueue.get();
        if (!queue.history().rows().contains(row)) {
            host.refreshView();
            return;
        }
        // Preserve in-flight work and the original reservation if this order was only paused.
        if (queue.findByEntryId(row.entryId()) != null) {
            for (var item : crafting.getQueueEntries()) {
                if (item.entryId.equals(row.entryId())) {
                    host.showEntry(item);
                    host.returnToHistory = true;
                    return;
                }
            }
            host.refreshView();
            return;
        }
        if (repeat) {
            var draft = row.draft();
            var result = crafting.enqueueDraftOrStart(draft);
            host.showResult(result);
            if (result.ok || queue.findByEntryId(draft.entryId) != null) host.focusQueue();
            else host.refreshView();
            return;
        }
        if (row.result() == ProductionHistory.Result.COMPLETED) {
            host.openCompletedOrder(row);
            return;
        }
        host.openPatternTree(row.draft());
        host.returnToHistory = true;
    }

    private void home(CommanderWidgets k, CommanderBounds card, List<QueueEntrySnapshot> pending,
                      boolean running, boolean progress) {
        var shown = visible();
        k.surface(card);
        var bounds = card.inset(HomeLayout.PAD);
        var p = k.colors;
        var bar = bounds.top(HomeLayout.HEADER);
        if (issuesOnly) {
            // 筛选时只操作可见订单，回到全部任务后再提供整队操作。
            int width = bar.w() >= 218 ? 96 : 30;
            k.button(bar.right(width), width == 30 ? "" : zhEn("全部任务", "All orders"),
                    Icon.LIST, Style.OUTLINE, zhEn("显示全部任务", "Show all orders"), this::clearIssueFilter);
            bar = bar.before(width + 6);
        } else if (!orders.isEmpty()) {
            int unit = 28;
            k.icon(bar.right(unit), Icon.MORE, zhEn("更多任务操作", "More task actions"), () -> {
                var options = List.of(
                        LiquidWidgets.MenuOption.action(MovementPanel.title(), Icon.ROUTE, false, () -> showMovements(k.ui, null)),
                    LiquidWidgets.MenuOption.action(zhEn("刷新设备并重算", "Refresh and replan"), Icon.REFRESH, false, host::replanQueue),
                        LiquidWidgets.MenuOption.action(zhEn("存回多余物品", "Store spare items"), Icon.STORAGE, false,
                                () -> host.depositFromHome(host.pointerX(), host.pointerY())),
                        new LiquidWidgets.MenuOption(zhEn("清空任务列表", "Clear task list"), "", Icon.TRASH, false, true, true, host::clearOrders));
                k.ui.openPointerMenu("home_queue_actions", zhEn("合成任务列表", "Crafting tasks"), options);
            });
            bar = bar.before(unit + 2);
            if (!tasks.isRunningQueue() && pending.stream().anyMatch(row -> !tasks.userPaused(row.entryId))) {
                int startW = bar.w() >= 230 ? 78 : unit;
                k.button(bar.right(startW), startW == unit ? "" : zhEn("全部开始", "Start all"),
                        Icon.PLAY, Style.OUTLINE, zhEn("全部开始", "Start all"), host::startAllOrders);
                bar = bar.before(startW + 4);
            }
            if (bar.w() >= 190 && (!running || !pending.isEmpty())) {
                int timeWidth = Math.min(122, bar.w() - 118);
                k.paint(bar.right(timeWidth), (w,h,over) -> drawQueueTime(k, w, h, over));
                bar = bar.before(timeWidth + 4);
            }
        }
        k.paint(bar, (w, h, over) -> {
            RtsIcons.draw(issuesOnly ? Icon.WARNING : Icon.LIST, 9, h / 2d, 16, issuesOnly ? p.trmDanger() : p.accent);
            String title = issuesOnly ? zhEn("异常任务", "Issues") : zhEn("合成任务列表", "Crafting tasks");
            if (!shown.isEmpty()) title += "  " + shown.size();
            strong(title, 22, 0, w - 24, h, 13, issuesOnly ? p.trmDanger() : p.ink);
            if (w >= 380 && !orders.isEmpty()) {
                int start = 40 + (int) Math.ceil(RtsTrueTypeFont.bold(13).width(title));
                text(zhEn("点任务查看合成树 · ↑ ↓ 调整顺序", "Click to view tree · ↑ ↓ to reorder"),
                        start, 0, w - start - 4, h, 11, p.muted);
            }
            if (over && !orders.isEmpty()) k.tooltip(zhEn("点任务查看合成树 · 点数量修改总量 · 箭头调整顺序 · 右键管理",
                    "Click for tree · Edit quantity · Arrows to reorder · Right-click to manage"));
        });
        var b = bounds.below(HomeLayout.HEADER);
        if (pending.isEmpty() && !running) {
            empty(k, b);
            return;
        }
        if (running) {
            var item = active;
            var line = b.top(HomeLayout.ACTIVE_ORDER);
            if (item != null && paused(item)) {
                int width = QueuePanel.startWidth(line.w());
                k.button(line.right(width).inset(2, 3), zhEn("继续", "Resume"), Icon.PLAY, Style.PRIMARY,
                        zhEn("继续当前任务", "Resume current task"), () -> {
                            if (paused(item)) host.startEntry(item);
                        });
                line = line.before(width);
            }
            var name = item == null ? line : line.before(28);
            if (item != null) k.button(line.right(26), "", Icon.TRASH, Style.DANGER,
                    zhEn("取消任务", "Cancel order"), () -> host.cancelOrder(item));
            var live = item == null ? null : ProductionQueue.get().findByEntryId(item.entryId);
            boolean editable = live != null && !live.isToolUpgrade();
            int editWidth = item == null ? 82 : quantityWidth(item, name.w());
            if (item != null) k.root.child(display(item.displayTarget, item.displayIconStack, 26).pos(name.x(), name.y() + 4));
            k.hit(name, (w, h, over) -> {
                if (over && item != null) k.ui.hoverItem(item.displayTarget, item.displayIconStack);
                String label = item == null ? job.targetName : product(item);
                String count = item == null ? String.valueOf(job.targetCount) : HomeStatus.count(item.target, item.count);
                int start = item == null ? 0 : 33;
                boolean onCount = over && host.pointerX() >= k.window.x() + name.right() - editWidth;
                int clock = progress && w >= 265 && job != null && job.plan != null ? Math.min(112, w / 3) : 0;
                strong(label, start, 0, w - start - editWidth - clock - 5, h, 14, over && !onCount ? p.accent : p.ink);
                if (clock > 0) right(OrderTiming.estimate(time(item, job.plan), true),
                        w - editWidth - clock, 0, clock - 7, h, 11, p.muted);
                if (item == null) right(count, w - editWidth, 0, editWidth, h, 13, p.muted);
                else quantity(k, item, w - editWidth, editWidth, h, editable, onCount);
                if (over && !onCount && item != null) k.tooltip(label + " " + count + timingTip(item) + QueuePanel.kitDetail(item.kitTargets, item.count)
                        + zhEn("\n左键查看合成树 · 右键管理任务", "\nLeft-click for the crafting tree · Right-click to manage"));
            }, button -> {
                if (button == 0 && editable && host.pointerX() >= k.window.x() + name.right() - editWidth)
                    host.editQueueEntryQuantity(item);
                else orderClick(k.ui, item, button);
            });
            b = b.below(HomeLayout.ACTIVE_ORDER);
            if (progress && b.h() >= HomeLayout.PROGRESS) {
                progress(k, b.top(HomeLayout.PROGRESS));
                b = b.below(HomeLayout.PROGRESS);
            }
            int messageHeight = Math.min(HomeLayout.STATUS, b.h());
            if (messageHeight >= 16) currentMessage(k, b.top(messageHeight));
            b = b.below(messageHeight + 3);
        }
        if (b.h() > 0 && !pending.isEmpty()) orderRows(k, issuesOnly ? "home_issues" : "home_orders", b, pending);
    }

    int orderCount() { return orders.size(); }
    Object queueKey() { return model; }

    void queuePanel(CommanderWidgets k, Runnable close) {
        var header = k.header.inset(k.pad, 0);
        k.title(header.before(32), zhEn("合成任务列表 · ", "Crafting tasks · ") + orders.size(), Icon.LIST);
        k.icon(header.right(28), Icon.CLOSE, zhEn("关闭", "Close"), close);
        if (orders.isEmpty()) {
            k.paint(k.body, (w,h,over) -> center(zhEn("还没有合成任务", "No crafting tasks yet"), 0,0,w,h,12,k.colors.muted));
            return;
        }
        var items = orders;
        var actions = QueuePanel.Command.values();
        var icons = new Icon[]{Icon.PIN, Icon.CHEVRON_UP, Icon.CHEVRON_DOWN, Icon.TRASH};
        var tips = new String[]{zhEn("置顶", "Move to top"), zhEn("上移", "Move up"),
                zhEn("下移", "Move down"), zhEn("取消任务", "Cancel order")};
        int width = k.body.w() - VIRTUAL_GUTTER;
        int cell = Math.max(1, Math.min(28, width / 8));
        int play = width - QueuePanel.startWidth(width);
        int actionsX = play - actions.length * cell;
        int origin = k.window.x() + k.body.x() + actionsX;
        var p = k.colors;
        k.virtualList(QueuePanel.SCROLL, k.body, items.size(), QueuePanel.PITCH, 22,
                i -> items.get(i).displayTarget, i -> items.get(i).displayIconStack, (i,w,h,over) -> {
            var item = items.get(i);
            var state = states.getOrDefault(item.entryId, State.QUEUED);
            int x = host.pointerX() - origin;
            if (over) rect(0,0,w,h - 1,4,p.hover);
            var machine = machine(item);
            int end = machine == null ? actionsX : actionsX - 24;
            strong(product(item), 34,0,end - 36,22,13,p.ink);
            String detail = HomeStatus.queueCount(item.target, item.count) + " · " + state.label();
            text(detail,34,21,end - 36,21,11,state.ink(p));
            if (over && x < end - actionsX) k.tooltip(product(item) + " · " + detail + QueuePanel.kitDetail(item.kitTargets, item.count));
            plus(k, machine, actionsX, h, over && x >= -24 && x < 0);
            playButton(k, item, play, width - play, h, over && x >= actions.length * cell);
            for (int a = 0; a < actions.length; a++) {
                boolean hover = over && x >= 0 && x / cell == a;
                // Top and up share the same first step. Only search for the edge on click.
                var step = actions[a] == QueuePanel.Command.TOP ? QueuePanel.Command.UP : actions[a];
                boolean enabled = step == QueuePanel.Command.REMOVE
                        ? ProductionQueue.get().indexOfEntryId(item.entryId) >= 0
                        : QueuePanel.destination(ProductionQueue.get(), item.entryId, step) >= 0;
                int color = !enabled ? RtsTheme.withAlpha(p.muted, .35f)
                        : icons[a] == Icon.TRASH ? p.trmDanger() : hover ? p.accent : p.ink;
                RtsIcons.draw(icons[a], actionsX + cell * (a + .5), h / 2d, 15, color);
                if (hover) k.tooltip(enabled ? tips[a] : zhEn("当前不可操作", "Unavailable for this order"));
            }
        }, (i, button) -> {
            int x = host.pointerX() - origin;
            if (button == 0 && x >= -24 && x < 0 && machine(items.get(i)) != null) {
                close.run();
                host.openMachine(machine(items.get(i)));
            } else if (button == 0 && x < 0) {
                close.run();
                host.showEntry(items.get(i));
            } else if (button == 0 && x >= 0 && x < actions.length * cell) {
                queueAction(k, items.get(i), actions[x / cell]);
            } else if (button == 0 && x >= actions.length * cell && x < width - actionsX
                    && mayStart(items.get(i))) {
                close.run();
                host.startEntry(items.get(i));
            }
        });
    }

    private void queueAction(CommanderWidgets k, QueueEntrySnapshot item, QueuePanel.Command action) {
        var queue = ProductionQueue.get();
        if (action == QueuePanel.Command.REMOVE) {
            host.cancelOrder(item);
            return;
        }
        int to = QueuePanel.destination(queue, item.entryId, action);
        if (to < 0) return;
        boolean moved = action == QueuePanel.Command.TOP ? crafting.moveQueueEntryToEdge(item.entryId, true)
                : crafting.moveQueueEntry(item.entryId, action == QueuePanel.Command.UP ? -1 : 1);
        if (moved) {
            k.ui.setScrollOffset(QueuePanel.SCROLL, QueuePanel.reveal(to, k.ui.getScrollOffset(QueuePanel.SCROLL), k.body.h()));
            host.refreshView();
        }
    }
}
