package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CraftingUiApi.ActiveJobSnapshot;
import com.gtnhrts.api.ui.CraftingUiApi.QueueEntrySnapshot;
import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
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
    private record RowKey(String id, int count, boolean selected, boolean locked, boolean executing, ProductionPlan plan) {}
    private record Model(List<RowKey> rows, boolean details, boolean paused, boolean running, boolean working,
                         boolean busy, ProductionPlan activePlan) {}
    private final LiquidCommanderScreen host;
    private final CraftingUiApi crafting = CraftingUiApi.get();
    private final TaskManager tasks = TaskManager.get();
    private List<QueueEntrySnapshot> orders = List.of();
    private ActiveJobSnapshot job;
    private TaskReport report;
    private QueueEntrySnapshot selected, active;
    private boolean details;
    private Model model;

    OrderBoard(LiquidCommanderScreen host) { this.host = host; }

    void update(List<QueueEntrySnapshot> orders, ActiveJobSnapshot job, TaskReport report) {
        this.orders = orders;
        this.job = job;
        this.report = report;
        selected = active = null;
        var keys = new ArrayList<RowKey>(orders.size());
        for (var item : orders) {
            var row = ProductionQueue.get().findByEntryId(item.entryId);
            boolean executing = tasks.isExecutingEntry(row);
            if (executing) active = item;
            if (item.selected) selected = item;
            keys.add(new RowKey(item.entryId, item.count, item.selected, tasks.isQuantityLocked(row), executing, item.lastPlan));
        }
        if (orders.isEmpty()) details = false;
        if (selected == null) selected = active != null ? active : orders.isEmpty() ? null : orders.get(0);
        model = new Model(keys, details, job != null && job.isPausedOrSuspended(), tasks.isRunningQueue(), job != null && job.active,
                tasks.terminalBusy(), job == null ? null : job.plan);
    }

    Object layoutKey() { return model; }

    boolean hasOrders() { return !orders.isEmpty(); }

    // The backpack only needs nine slots. Reuse the free space for a live queue on wide windows.
    void inventoryQueue(CommanderWidgets k, CommanderBounds area) {
        var p = k.colors;
        k.button(area.top(InventoryLayout.BAG_HEADER).left(130), zhEn("合成队列", "Craft queue"),
                Icon.CHEVRON_RIGHT, Style.TEXT, null, () -> host.openCraftingSubTab("queue"));
        var b = area.below(InventoryLayout.BAG_HEADER);
        var copy = List.copyOf(orders);
        k.virtualList("inventory_orders", b, copy.size(), 28, i -> copy.get(i).target,
                (i, w, h, over) -> {
                    var item = copy.get(i);
                    if (over) rect(0,1,w,h - 2,3,p.hover);
                    var state = status(item);
                    text(item.displayName, 27, 0, w - 155, h, 12, p.ink);
                    right(HomeStatus.count(item.target, item.count), w - 129, 0, 65, h, 11, p.muted);
                    right(state, w - 63, 0, 61, h, 11, statusColor(item,p));
                    if (over) k.tooltip(item.displayName + " · " + state);
                }, (i, button) -> { if (button == 0) open(copy.get(i)); });
    }
    boolean back() {
        if (!details) return false;
        details = false;
        host.refreshView();
        return true;
    }

    private void select(QueueEntrySnapshot item, boolean compact) {
        int index = host.indexOfEntry(item);
        if (index < 0) return;
        crafting.setSelectedQueueIndex(index);
        details = compact;
        host.refreshView();
    }

    void open(QueueEntrySnapshot item) {
        host.openCraftingSubTab("queue");
        select(item, false);
    }

    private boolean active(QueueEntrySnapshot item) { return item != null && active != null && item.entryId.equals(active.entryId); }
    private boolean locked(QueueEntrySnapshot item) {
        return tasks.isQuantityLocked(ProductionQueue.get().findByEntryId(item.entryId));
    }

    private String status(QueueEntrySnapshot item) {
        if (active(item)) return report != null ? report.state().label() : zhEn("准备中", "Preparing");
        if (locked(item)) return zhEn("已暂停", "Suspended");
        if (item.lastPlan != null && !item.lastPlan.success && !crafting.showingPreviousSnapshot()
                && !crafting.showPreviewLoading(item.lastPlan)) {
            if (!item.lastPlan.routeStationShortfalls.isBlank()) return zhEn("缺少设备", "Missing machine");
            return !item.lastPlan.missing.isEmpty() ? zhEn("缺少材料", "Missing items") : zhEn("需要检查", "Check order");
        }
        return zhEn("排队中", "Queued");
    }

    private int statusColor(QueueEntrySnapshot item, RtsTheme.Palette p) {
        if (active(item)) return report == null || !report.alert() ? p.trmOk() : p.trmWarn();
        return locked(item) || item.lastPlan != null && !item.lastPlan.success ? p.trmWarn() : p.muted;
    }

    private IWidget row(CommanderWidgets k, QueueEntrySnapshot item, int width, int height, boolean compact, boolean home) {
        var p = k.colors;
        int art = Math.min(36, height - 10);
        boolean picked = !home && selected != null && selected.entryId.equals(item.entryId);
        var button = k.action(width, height, (w, h, over) -> {
            if (picked || over) rect(0, 1, w, h - 2, 4, picked ? p.trmAccentSoft() : p.hover);
            if (picked) rect(0, 2, 3, h - 4, 1, p.accent);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            int start = art + 14;
            strong(item.displayName, start, 4, w - start - 6, h / 2 - 3, 13, p.ink);
            text(HomeStatus.count(item.target, item.count), start, h / 2 - 1, (w - start) / 2, h / 2 - 2, 12, p.muted);
            right(status(item), start + (w - start) / 2, h / 2 - 1, (w - start) / 2 - 6, h / 2 - 2, 11, statusColor(item, p));
            if (over) k.tooltip(item.displayName + " · " + status(item));
        }, mouse -> {
            if (mouse == 1) host.showEntry(item);
            else if (mouse == 0) {
                if (home) open(item);
                else select(item, compact);
            }
        });
        return button.child(display(item.target, item.iconStack, art).pos(7, (height - art) / 2));
    }

    void build(CommanderWidgets k, boolean patterns, CraftTerminal terminal) {
        var b = k.body;
        int gap = k.pad;
        int title = Math.min(36, Math.max(28, b.h() / 14));
        boolean compact = b.w() < 590;
        if (!compact) details = false;
        int leftW = compact || patterns ? b.w() : Math.max(221, b.w() * 36 / 100);
        var left = b.left(leftW);
        var menu = left.top(title);
        if (compact && details && !patterns && selected != null) {
            k.button(menu.left(120), zhEn("返回队列", "Back to queue"), Icon.CHEVRON_LEFT, Style.TEXT, null, this::back);
            detail(k, b.below(title + 4), selected);
            return;
        }
        k.tabs(menu.before(36).left(265), new String[]{zhEn("合成队列", "Queue"), zhEn("我的配方", "My recipes")},
                patterns ? 1 : 0, index -> host.openCraftingSubTab(index == 0 ? "queue" : "pinned"));
        if (patterns) {
            terminal.patterns().build(k, b.below(title + gap));
            return;
        }
        k.icon(menu.right(32), Icon.PLUS, zhEn("添加合成任务", "Add order"), host::searchForItem);
        if (selected == null) {
            empty(k, b.below(title));
            return;
        }
        var bottom = left.bottom(32);
        var list = left.below(title + 6).above(38);
        int rowHeight = Math.max(37, Math.min(44, list.h() / 10));
        k.list("orders", list, orders.size(), i -> row(k, orders.get(i), list.w() - 8, rowHeight, compact, false));
        k.button(bottom.left(Math.min(110, bottom.w() - 104)), zhEn("全部开始", "Start all"), Style.OUTLINE,
                tasks.isRunningQueue() ? null : host::startAllOrders);
        k.icon(bottom.right(30), Icon.TRASH, zhEn("清空队列", "Clear queue"), host::clearOrders);
        k.icon(bottom.right(65).left(30), Icon.REFRESH, zhEn("刷新附近设备并重算队列，不开箱",
                "Refresh nearby devices and replan without opening containers"), host::replanQueue);
        k.icon(bottom.right(100).left(30), Icon.STORAGE, zhEn("把多余物品存入仓库", "Store spare items"),
                () -> host.depositFromHome(host.pointerX(), host.pointerY()));
        if (!compact) detail(k, b.after(leftW + gap), selected);
    }

    void empty(CommanderWidgets k, CommanderBounds space) {
        var message = space.top(space.h() / 2).bottom(48);
        k.paint(message, (w, h, over) -> center(zhEn("还没有合成任务", "No orders yet"), 0, 0, w, h, 14, k.colors.muted));
        var button = space.below(space.h() / 2).top(34);
        k.button(button.inset(Math.max(0, button.w() - 130) / 2, 0), zhEn("选择物品", "Choose an item"),
                Style.PRIMARY, host::searchForItem);
    }

    private void detail(CommanderWidgets k, CommanderBounds area, QueueEntrySnapshot item) {
        k.surface(area);
        var b = area.inset(k.pad);
        var p = k.colors;
        int row = Math.min(36, Math.max(26, b.h() / 13));
        boolean active = active(item);
        var plan = active && job != null && job.active ? job.plan : item.lastPlan;
        boolean frozen = locked(item);
        var title = b.top(row + 8);
        var itemName = title.before(110);
        k.root.child(display(item.target, item.iconStack, row).pos(title.x(), title.y() + 3));
        k.paint(itemName.after(row + 6), (w, h, over) -> {
            strong(item.displayName, 0, 0, w, h, 15, p.ink);
            if (over) k.tooltip(item.displayName);
        });
        k.button(title.right(110), zhEn("查看合成树", "Recipe tree"), Icon.TREE, Style.TEXT, null, () -> host.showEntry(item));
        b = b.below(title.h() + 3);
        var amount = b.top(row);
        boolean fluid = TerminalCatalog.fluid(item.target);
        k.paint(amount.left(amount.w() / 2), (w, h, over) ->
                text(zhEn("合成数量  ", "Quantity  ") + HomeStatus.count(item.target, item.count), 0, 0, w, h, 13, p.ink));
        if (frozen) k.button(amount.right(118), zhEn("再合成一份", "New order"), Style.OUTLINE,
                () -> host.openQuantityPicker(item.target, item.iconStack));
        else {
            String hint = OrderSheet.stepHint(fluid);
            k.icon(amount.right(72).left(32), Icon.MINUS, zhEn("减少数量 · ", "Decrease · ") + hint,
                    () -> change(item, -1));
            k.icon(amount.right(32), Icon.PLUS, zhEn("增加数量 · ", "Increase · ") + hint,
                    () -> change(item, 1));
        }
        b = b.below(row + 5);
        var footer = b.bottom(row);
        k.button(footer.left(Math.min(102, b.w() / 3)), active || frozen ? zhEn("取消任务", "Cancel order")
                : zhEn("移出队列", "Remove"), Style.DANGER, () -> host.cancelOrder(item));
        if (active && job != null && job.active) {
            k.button(footer.right(116), job.isPausedOrSuspended() ? zhEn("继续合成", "Resume") : zhEn("暂停合成", "Pause"),
                    Style.OUTLINE, () -> {
                        if (tasks.isExecutingEntry(ProductionQueue.get().findByEntryId(item.entryId))
                                && tasks.getActiveJob() != null) host.showToast(tasks.togglePauseOrStopFromHotkey());
                        host.refreshView();
                    });
        } else if (!active) {
            String caption = tasks.terminalBusy() ? zhEn("排到下一项", "Craft next")
                    : frozen ? zhEn("继续合成", "Resume") : zhEn("开始合成", "Start");
            k.button(footer.right(118), caption, Style.PRIMARY, () -> host.startEntry(item));
        }
        b = b.above(row + 8);
        if (active && job != null && job.active) {
            progress(k, b.top(36));
            b = b.below(38);
        }
        int alertHeight = Math.min(92, Math.max(38, b.h() / 3));
        var note = b.bottom(alertHeight);
        var list = b.above(alertHeight + 5);
        if (plan != null && !plan.stages.isEmpty()) {
            int lineH = Math.max(30, Math.min(45, list.h() / 5));
            k.list("steps_" + item.entryId, list, plan.stages.size(), index -> {
                var step = plan.stages.get(index);
                return k.action(list.w() - 9, lineH, (w, h, hover) -> {
                    var running = tasks.getActiveJob();
                    boolean same = active && running != null && running.getPlan() == plan;
                    boolean done = same && running.isStageCompleted(step.stageIndex);
                    boolean busy = same && running.isStageRunning(step.stageIndex);
                    rect(0, h - 1, w, 1, 0, p.trmHairline());
                    String label = step.recipe.primaryOutput.displayName + " " + HomeStatus.count(step.recipe.primaryOutput, step.expectedOutputCount);
                    if (h > 36) {
                        strong(label, 0, 1, w - 78, h / 2, 12, p.ink);
                        text(RtsI18n.machineName(step.recipe.machineId), 0, h / 2, w - 78, h / 2 - 1, 11, p.muted);
                    } else text(label, 0, 0, w - 78, h, 12, p.ink);
                    String state = done ? zhEn("已完成", "Done") : busy ? zhEn("进行中", "Active") : zhEn("等待中", "Waiting");
                    right(state, w - 76, 0, 74, h, 11, done ? p.trmOk() : busy ? p.accent : p.muted);
                    if (hover) k.tooltip(label + " · " + RtsI18n.machineName(step.recipe.machineId));
                }, null);
            });
        } else if (plan != null) {
            var lines = OrderMaterials.rows(plan);
            k.list("issues_" + item.entryId, list, lines.size(), i -> OrderSheet.line(k, lines.get(i), list.w() - 9, 33));
        }
        if (active) currentMessage(k, note);
        else k.paint(note, (w, h, over) -> {
            String msg = frozen ? zhEn("上次合成未结束，可以继续", "An interrupted order is available")
                    : plan == null ? zhEn("正在检查材料和设备…", "Checking materials…")
                    : plan.success ? zhEn("材料齐全", "Ready") : OrderMaterials.issue(plan);
            text(msg, 0, 0, w, h, 13, plan != null && !plan.success ? p.trmWarn() : p.muted);
            if (over) k.tooltip(msg);
        });
    }

    private void change(QueueEntrySnapshot item, int delta) {
        if (locked(item)) return;
        int amount = buttonStep(delta, GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), TerminalCatalog.fluid(item.target));
        host.changeCount(item, amount);
    }

    static int buttonStep(int direction, boolean shift, boolean ctrl, boolean fluid) {
        return LiquidOverlays.QuantityMath.wheelStepDelta(Integer.signum(direction), shift, ctrl, fluid);
    }

    void progress(CommanderWidgets k, CommanderBounds bounds) {
        var p = k.colors;
        k.paint(bounds, (w, h, over) -> {
            if (job == null || !job.active) return;
            text(zhEn("已完成的步骤", "Steps completed"), 0, 0, w - 90, h - 9, 12, p.muted);
            right(job.completedStages + " / " + job.totalStages, w - 90, 0, 90, h - 9, 12, p.ink);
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

    void home(CommanderWidgets k, CommanderBounds bounds) {
        var p = k.colors;
        var bar = bounds.top(32);
        k.title(bar.before(104), zhEn("当前任务", "Current order"));
        k.button(bar.right(102), zhEn("合成队列", "Queue"), Icon.LIST, Style.TEXT, null, () -> host.openCraftingSubTab("queue"));
        var b = bounds.below(36);
        if (orders.isEmpty() && (job == null || !job.active)) {
            empty(k, b);
            return;
        }
        if (active != null || job != null && job.active) {
            var item = active;
            var name = b.top(44);
            if (item != null) k.root.child(display(item.target, item.iconStack, 35).pos(name.x(), name.y() + 4));
            k.hit(item == null ? name : name.after(42), (w, h, over) -> {
                String label = item == null ? job.targetName : item.displayName;
                String count = item == null ? String.valueOf(job.targetCount) : HomeStatus.count(item.target, item.count);
                strong(label, 0, 0, w - 82, h, 15, over ? p.accent : p.ink);
                right(count, w - 82, 0, 82, h, 13, p.muted);
            }, button -> { if (item != null) open(item); });
            b = b.below(46);
            if (job != null && job.active && b.h() >= 86) {
                progress(k, b.top(33));
                b = b.below(37);
            }
            int messageHeight = Math.min(64, b.h());
            currentMessage(k, b.top(messageHeight));
            b = b.below(messageHeight + 4);
        }
        var pending = orders.stream().filter(row -> !active(row)).toList();
        var list = b;
        if (list.h() >= 40) k.list("home_orders", list, pending.size(),
                i -> row(k, pending.get(i), list.w() - 8, 46, false, true));
    }
}
