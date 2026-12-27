package com.gtnhrts.ui.screen;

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
        SUPPLIES(Icon.WARNING, "缺料", "Missing"), STATION(Icon.ERROR, "缺设备", "Station"), BLOCKED(Icon.WARNING, "异常", "Blocked");

        final Icon icon;
        private final String zh, en;
        State(Icon icon, String zh, String en) { this.icon = icon; this.zh = zh; this.en = en; }
        String label() { return zhEn(zh, en); }
        boolean issue() { return this != QUEUED && this != RUN; }
        boolean fault() { return this == BLOCKED || this == STATION || this == SUPPLIES; }
        int ink(RtsTheme.Palette p) {
            return switch (this) {
                case RUN -> p.accent;
                case QUEUED -> p.muted;
                case PAUSED, WAIT, SUPPLIES -> p.trmWarn();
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
            boolean executing = tasks.isExecutingEntry(row);
            if (executing) active = item;
            var plan = item.lastPlan;
            boolean stale = plan != null && !plan.success && (crafting.showingPreviousSnapshot() || crafting.showPreviewLoading(plan));
            var state = state(executing, tasks.isQuantityLocked(row), job, report, stale ? null : plan);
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
        return List.of(model, issuesOnly, showHistory, showHistory ? ProductionQueue.get().history().rows() : List.of());
    }

    boolean back() {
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

    private static String product(QueueEntrySnapshot item) {
        return RecipeLabels.name(item.displayTarget, item.displayIconStack);
    }

    private void paintOrder(CommanderWidgets k, QueueEntrySnapshot item, State state, int w, int h, boolean over) {
        var p = k.colors;
        int ink = state.ink(p);
        int half = h / 2, start = 34;
        String amount = HomeStatus.queueCount(item.target, item.count);
        int width = Math.min(w / 2, 6 + (int) Math.ceil(RtsTrueTypeFont.regular(11).width(amount)));
        strong(product(item), start, 0, w - start - width - 6, half, 13, p.ink);
        right(amount, w - width - 4, 0, width, half, 11, p.ink);
        var glyph = state.icon != null ? state.icon : state == State.WAIT ? Icon.CLOCK
                : state == State.STATION ? Icon.ERROR : Icon.WARNING;
        RtsIcons.draw(glyph, start + 6, half + (h - half) / 2d, 12, ink);
        String description = state.label();
        var plan = timedPlan(item);
        if (plan != null) description += " · " + OrderTiming.estimate(time(item, plan), active(item));
        if (active(item) && report != null) description += " · " + report.subtitle();
        else if (state == State.WAIT && ServerUtilitiesClaims.checkingStations())
            description = ServerUtilitiesClaims.workspaceStatus().isEmpty() ? zhEn("核对设备", "Checking stations")
                    : ServerUtilitiesClaims.workspaceStatus();
        else if (item.lastPlan != null && state.issue() && !item.lastPlan.success)
            description += " · " + OrderMaterials.issue(item.lastPlan);
        text(description, start + 16, half - 1, w - start - 20, h - half, 11, ink);
        if (over) k.tooltip(product(item) + " " + amount + " · " + state.label() + timingTip(item)
                + zhEn("\n左键查看合成树 · 右键管理任务", "\nLeft-click for the crafting tree · Right-click to manage"));
    }

    private void orderRows(CommanderWidgets k, String id, CommanderBounds area, List<QueueEntrySnapshot> items) {
        var p = k.colors;
        k.virtualList(id, area, items.size(), UiDensity.current().order, 22, i -> items.get(i).displayTarget,
                i -> items.get(i).displayIconStack, (i,w,h,over) -> {
            var item = items.get(i);
            if (over) rect(0, 0, w, h - 1, 3, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            paintOrder(k, item, states.getOrDefault(item.entryId, State.QUEUED), w, h, over);
        }, (i, mouse) -> orderClick(k.ui, items.get(i), mouse));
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
        boolean isLocked = tasks.isQuantityLocked(row);
        var currentJob = tasks.getActiveJob();
        if (tasks.isExecutingEntry(row) && currentJob != null) {
            boolean paused = currentJob.isPausedOrSuspended();
            options.add(LiquidWidgets.MenuOption.action(
                    paused ? zhEn("继续合成", "Resume") : zhEn("暂停合成", "Pause"),
                    paused ? Icon.PLAY : Icon.PAUSE, false, () -> {
                        ui.closePopup();
                        if (tasks.getActiveJob() == currentJob && tasks.isExecutingEntry(row)
                                && currentJob.isPausedOrSuspended() == paused) host.showToast(tasks.togglePauseOrStopFromHotkey());
                        host.refreshView();
                    }));
        } else if (!isLocked) {
            if (!row.isToolUpgrade()) {
                options.add(LiquidWidgets.MenuOption.action(zhEn("修改数量", "Edit quantity"), Icon.EDIT, false,
                        () -> { ui.closePopup(); host.editQueueEntryQuantity(item); }));
                boolean fluid = TerminalCatalog.fluid(item.target);
                int step = fluid ? 1000 : 1;
                if (row.getCount() <= ProductionQueue.QueueEntry.maxAllowedCount(row.target) - step) {
                    options.add(LiquidWidgets.MenuOption.action(
                            fluid ? zhEn("增加数量 (+1000 L)", "Add 1000 L") : zhEn("增加数量 (+1)", "Add 1"),
                            Icon.PLUS, false, () -> {
                                ui.closePopup();
                                host.changeCount(item, step);
                                host.refreshView();
                            }));
                }
            }
            if (queue.canMoveEntry(index, index - 1)) {
                options.add(LiquidWidgets.MenuOption.action(zhEn("上移", "Move up"), Icon.CHEVRON_UP, false, () -> {
                    ui.closePopup();
                    crafting.moveQueueEntry(item.entryId, -1);
                    host.refreshView();
                }));
            }
            if (queue.canMoveEntry(index, index + 1)) {
                options.add(LiquidWidgets.MenuOption.action(zhEn("下移", "Move down"), Icon.CHEVRON_DOWN, false, () -> {
                    ui.closePopup();
                    crafting.moveQueueEntry(item.entryId, 1);
                    host.refreshView();
                }));
            }
        }
        options.add(new LiquidWidgets.MenuOption(
                isLocked ? zhEn("取消任务", "Cancel order") : zhEn("移除", "Remove"),
                "", Icon.TRASH, false, !options.isEmpty(), true, () -> { ui.closePopup(); host.cancelOrder(item); }));
        ui.openPointerMenu("home_order_menu",
                product(item) + "  " + HomeStatus.count(item.target, row.getCount()), options);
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
        showHistory = false;
        filter(false);
    }

    private void filter(boolean issues) {
        if (issuesOnly == issues) return;
        issuesOnly = issues;
        host.refreshView();
    }

    void empty(CommanderWidgets k, CommanderBounds space) {
        var message = space.top(space.h() / 2).bottom(36);
        k.illustration(space.top(message.y() - space.y() - 6), com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_QUEUE);
        k.paint(message, (w, h, over) -> center(zhEn("还没有合成任务", "No orders yet"), 0, 0, w, h, 14, k.colors.muted));
        var button = space.below(space.h() / 2).top(34);
        k.button(button.inset(Math.max(0, button.w() - 130) / 2, 0), zhEn("选择样板", "Choose pattern"),
                Icon.QUEUE_ADD, Style.PRIMARY, null, host::findPattern);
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
            text(OrderTiming.estimate(timing, true), 0, 0, w - width, h - 9, 11, p.muted);
            right((w >= 206 ? count + " · " : "") + timing.workPercent() + "%", w - width, 0, width, h - 9, 12, p.ink);
            if (over) k.tooltip(zhEn("已完成的步骤 ", "Steps completed ") + count
                    + "\n" + OrderTiming.summary(job.plan, timing, true));
            CommanderSkin.progressBar(p, 0, h - 7, w, 6, timing.workPercent() / 100d, p.accent, !job.isPausedOrSuspended());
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

    private void history(CommanderWidgets k, HomeLayout layout) {
        var rows = ProductionQueue.get().history().rows();
        var card = layout.queueCard(rows.size(), false, false);
        k.surface(card);
        var bounds = card.inset(CommanderBounds.GAP);
        var bar = bounds.top(32);
        var p = k.colors;
        int width = bar.w() >= 240 ? 100 : 30;
        String back = zhEn("返回队列", "Back to queue");
        k.button(bar.right(width), width == 30 ? "" : back, Icon.LIST, Style.OUTLINE, back, this::back);
        k.title(bar.before(width + 4), zhEn("合成记录", "Craft history"), Icon.CLOCK);
        var area = bounds.below(HomeLayout.QUEUE_HEADER);
        if (rows.isEmpty()) {
            k.paint(area, (w,h,over) -> center(zhEn("还没有合成记录", "No past orders"), 0,0,w,h,13,p.muted));
            return;
        }
        k.virtualList("home_craft_history", area, rows.size(), UiDensity.current().order, 22,
                i -> rows.get(i).target(), i -> ItemKeyAdapter.toStack(rows.get(i).target()), (i,w,h,over) -> {
            var row = rows.get(i);
            if (over) rect(0, 0, w, h - 1, 3, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            String name = RecipeLabels.name(row.target());
            String amount = HomeStatus.queueCount(row.target(), row.count());
            int half = h / 2, rightWidth = Math.min(w / 2, 8 + (int) Math.ceil(RtsTrueTypeFont.regular(11).width(amount)));
            strong(name, 34, 0, w - 38 - rightWidth, half, 13, p.ink);
            right(amount, w - rightWidth - 4, 0, rightWidth, half, 11, p.ink);
            String status = switch (row.result()) {
                case COMPLETED -> zhEn("已完成", "Completed");
                case CANCELLED -> zhEn("已取消", "Cancelled");
                case FAILED -> zhEn("未完成", "Failed");
            };
            String stamp = HISTORY_TIME.format(java.time.Instant.ofEpochMilli(row.time()).atZone(java.time.ZoneId.systemDefault()));
            boolean retained = ProductionQueue.get().findByEntryId(row.entryId()) != null;
            String action = retained ? zhEn("查看原单", "View order") : zhEn("再次合成", "Craft again");
            int room = w >= 240 ? 78 : 0;
            text(status + " · " + stamp, 34, half - 1, w - 38 - room, h - half, 11,
                    row.result() == ProductionHistory.Result.FAILED ? p.trmDanger() : p.muted);
            if (room > 0) right(action, w - room - 4, half - 1, room, h - half, 11, p.accent);
            if (over) k.tooltip(name + " " + amount + " · " + status + " · " + stamp
                    + zhEn("\n左键", "\nLeft-click to ") + action + zhEn(" · 右键管理记录", " · Right-click to manage"));
        }, (i, mouse) -> {
            var row = rows.get(i);
            if (mouse == 0) revisit(row);
            else if (mouse == 1) k.ui.openPointerMenu("order_history_actions",
                    RecipeLabels.name(row.target()), List.of(LiquidWidgets.MenuOption.action(
                            zhEn("删除这条记录", "Delete history entry"), Icon.TRASH, false, () -> {
                                k.ui.closePopup();
                                var queue = ProductionQueue.get();
                                queue.history().forget(row);
                                queue.flushQueue();
                                host.refreshView();
                            })));
        });
    }

    void openHistory() {
        issuesOnly = false;
        showHistory = true;
        host.refreshView();
    }

    private void revisit(ProductionHistory.Row row) {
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
        host.openPatternTree(row.draft());
        host.returnToHistory = true;
    }

    void home(CommanderWidgets k, HomeLayout layout) {
        if (showHistory) {
            history(k, layout);
            return;
        }
        var shown = visible();
        var pending = shown.stream().filter(row -> !active(row)).toList();
        boolean running = issuesOnly ? active != null && shown.contains(active)
                : active != null || job != null && job.active;
        boolean progress = running && job != null && job.active;
        var card = layout.queueCard(pending.size(), running, progress);
        k.surface(card);
        var bounds = card.inset(CommanderBounds.GAP);
        var p = k.colors;
        var bar = bounds.top(32);
        if (!issuesOnly) {
            int width = bar.w() >= (orders.isEmpty() ? 234 : 342) ? 100 : 28;
            String label = zhEn("合成记录", "History");
            k.button(bar.right(width), width == 28 ? "" : label, Icon.CLOCK, Style.OUTLINE, label, this::openHistory);
            bar = bar.before(width + 4);
        }
        if (issuesOnly) {
            // 筛选时只操作可见订单，回到全部任务后再提供整队操作。
            int width = bar.w() >= 218 ? 96 : 30;
            k.button(bar.right(width), width == 30 ? "" : zhEn("全部任务", "All orders"),
                    Icon.LIST, Style.OUTLINE, zhEn("显示全部任务", "Show all orders"), this::clearIssueFilter);
            bar = bar.before(width + 6);
        } else if (!orders.isEmpty()) {
            int unit = 28;
            k.icon(bar.right(unit), Icon.MORE, zhEn("其他队列操作", "More queue actions"), () -> {
                var options = List.of(
                        LiquidWidgets.MenuOption.action(zhEn("刷新设备并重算", "Refresh and replan"), Icon.REFRESH, false, host::replanQueue),
                        LiquidWidgets.MenuOption.action(zhEn("存回多余物品", "Store spare items"), Icon.STORAGE, false,
                                () -> host.depositFromHome(host.pointerX(), host.pointerY())),
                        new LiquidWidgets.MenuOption(zhEn("清空队列", "Clear queue"), "", Icon.TRASH, false, true, true, host::clearOrders));
                k.ui.openPointerMenu("home_queue_actions", zhEn("合成队列", "Craft queue"), options);
            });
            bar = bar.before(unit + 2);
            if (!pending.isEmpty() && !tasks.isRunningQueue()) {
                int startW = bar.w() >= 230 ? 78 : unit;
                k.button(bar.right(startW), startW == unit ? "" : zhEn("全部开始", "Start all"),
                        Icon.PLAY, Style.OUTLINE, zhEn("全部开始", "Start all"), host::startAllOrders);
                bar = bar.before(startW + 4);
            }
            if (bar.w() >= 190) {
                int timeWidth = Math.min(122, bar.w() - 118);
                k.paint(bar.right(timeWidth), (w,h,over) -> drawQueueTime(k, w, h, over));
                bar = bar.before(timeWidth + 4);
            }
        }
        k.paint(bar, (w, h, over) -> {
            RtsIcons.draw(issuesOnly ? Icon.WARNING : Icon.LIST, 9, h / 2d, 16, issuesOnly ? p.trmDanger() : p.accent);
            String title = issuesOnly ? zhEn("异常任务", "Issues") : zhEn("合成队列", "Craft queue");
            if (!shown.isEmpty()) title += "  " + shown.size();
            strong(title, 22, 0, w - 24, h, 13, issuesOnly ? p.trmDanger() : p.ink);
            if (over && !orders.isEmpty()) k.tooltip(zhEn("左键查看合成树 · 右键移除/上下移/改数量",
                    "Left-click: crafting tree · Right-click: remove, reorder, or edit quantity"));
        });
        var b = bounds.below(HomeLayout.QUEUE_HEADER);
        if (pending.isEmpty() && !running) {
            empty(k, b);
            return;
        }
        if (running) {
            var item = active;
            var name = b.top(44);
            if (item != null) k.root.child(display(item.displayTarget, item.displayIconStack, 35).pos(name.x(), name.y() + 4));
            k.hit(name, (w, h, over) -> {
                String label = item == null ? job.targetName : product(item);
                String count = item == null ? String.valueOf(job.targetCount) : HomeStatus.count(item.target, item.count);
                int start = item == null ? 0 : 42;
                strong(label, start, 0, w - start - 82, h, 15, over ? p.accent : p.ink);
                right(count, w - 82, 0, 82, h, 13, p.muted);
                if (over && item != null) k.tooltip(label + " " + count + timingTip(item)
                        + zhEn("\n左键查看合成树 · 右键管理任务", "\nLeft-click for the crafting tree · Right-click to manage"));
            }, button -> orderClick(k.ui, item, button));
            b = b.below(HomeLayout.ACTIVE_ORDER);
            if (progress && b.h() >= 86) {
                progress(k, b.top(HomeLayout.PROGRESS - CommanderBounds.TOOL_GAP));
                b = b.below(HomeLayout.PROGRESS);
            }
            int messageHeight = Math.min(HomeLayout.STATUS, b.h());
            currentMessage(k, b.top(messageHeight));
            b = b.below(messageHeight + CommanderBounds.TOOL_GAP);
        }
        if (b.h() >= UiDensity.current().order) orderRows(k, issuesOnly ? "home_issues" : "home_orders", b, pending);
    }
}
