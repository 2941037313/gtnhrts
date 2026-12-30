package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.ui.glass.RtsIcons;
import net.minecraft.item.ItemStack;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** The same order sheet is shown in the inventory split view and over NEI or a queue. */
final class OrderSheet {
    record Preview(ItemKey item, int amount, String error, ProductionPlan plan, boolean unavailable, boolean busy,
                   String pin, String lastRecipe, int stock, boolean editingQueue) {}

    interface Events {
        void close();
        void adjust(int direction);
        void preset(int amount);
        void editPattern();
        void openTree();
        default void machine(ItemKey item) {}
        void enqueue();
        void submit();
        void retry();
        void savePattern();
        default boolean canSavePattern() { return false; }
        default void makeFirst(ItemKey item) {}
        void input(int x, int y, int w, int h, int mx, int my);
    }

    static final String INPUT = "overlay_qty_input";
    private CommanderBounds stepper;
    private final WheelHint quantityHint = new WheelHint();
    private LiquidWidgets owner;

    void resetWheel() { stepper = null; owner = null; }

    boolean acceptsWheel(int x, int y) {
        if (!onStepper(x, y)) return false;
        int size = stepper.h();
        if (stepper.left(size).contains(x, y) || stepper.right(size).contains(x, y)) return true;
        return stepper.inset(size + 5, 0).contains(x, y) && INPUT.equals(owner.getFocusedInputId());
    }

    boolean onStepper(int x, int y) { return stepper != null && stepper.contains(x, y); }

    /** 数字输入始终是件数或升数。液体预设使用目标配方单次产量，不能拿计划的总产量再乘一次。 */
    static int presetAmount(ItemKey target, ProductionPlan plan, int times) {
        if (!TerminalCatalog.fluid(target)) return times;
        if (plan == null) return 0;
        var recipe = plan.rootTree == null ? null : plan.rootTree.recipe;
        if (recipe == null || !target.equals(recipe.primaryOutput)) {
            recipe = null;
            for (int i = plan.stages.size() - 1; i >= 0; i--) {
                var candidate = plan.stages.get(i).recipe;
                if (target.equals(candidate.primaryOutput)) {
                    recipe = candidate;
                    break;
                }
            }
        }
        if (recipe == null || recipe.primaryOutputCount <= 0) return 0;
        long liters = (long) times * recipe.primaryOutputCount;
        return liters > com.gtnhrts.production.recipe.ProductionQueue.QueueEntry.maxAllowedCount(target)
                ? -1 : (int) liters;
    }

    static int presetCount(ItemKey target, int current, int preset, boolean multiple) {
        int max = com.gtnhrts.production.recipe.ProductionQueue.QueueEntry.maxAllowedCount(target);
        if (preset <= 0) return current;
        long next = multiple ? (Math.max(0, current) / preset + 1L) * preset : preset;
        return (int) Math.min(max, next);
    }

    /** 数量输入、加减和四个预设在同一行。返回左侧可滚轮调整的范围。 */
    static CommanderBounds presets(CommanderWidgets k, CommanderBounds area, ItemKey target, ProductionPlan plan, int selected,
                                   java.util.function.IntConsumer apply) {
        int shortcutWidth = Math.min(244, Math.min(area.w() - 120, area.w() / 2));
        if (shortcutWidth < 104) return area;
        var buttons = area.right(shortcutWidth);
        boolean fluid = TerminalCatalog.fluid(target);
        for (int i = 0; i < 4; i++) {
            int times = 8 << i;
            int value = presetAmount(target, plan, times);
            String label = (fluid ? "×" : "") + times;
            String hint = value == 0 ? zhEn("选择做法后按每批升数换算", "Choose a recipe for liters per batch")
                    : value < 0 ? zhEn("超过单次下单上限", "Exceeds order limit")
                    : zhEn("左键设为 ", "Click to set ") + value + (fluid ? " L" : "")
                    + zhEn(" · Shift+左键跳到下一个整倍数", " · Shift+click for the next multiple");
            k.button(buttons.cell(i, 4, 3), label, null, value > 0 && selected == value ? Style.PRIMARY : Style.OUTLINE,
                    hint, value > 0 ? () -> apply.accept(value) : null);
        }
        return area.before(shortcutWidth + 6);
    }

    void build(CommanderWidgets k, Preview data, ItemStack stack, Events events) {
        var p = k.colors;
        var b = k.body;
        var header = k.header.inset(k.pad, 0);
        var plan = data.plan;
        boolean timed = plan != null && plan.success && !plan.stages.isEmpty();
        var heading = header.before(35);
        int titleWidth = Math.min(112, heading.w() / 2);
        k.title(heading.left(titleWidth), data.editingQueue ? zhEn("修改数量", "Edit quantity") : zhEn("合成预览", "Craft preview"));
        k.paint(heading.after(titleWidth), (w, h, over) -> {
            String estimate = !timed ? OrderTiming.awaitingEstimate(plan)
                    : w < 84 ? OrderTiming.compact(plan.timeline()) : OrderTiming.estimate(plan.timeline(), false);
            right(estimate, 0, 0, w, h, 11, timed ? p.accent : p.muted);
            if (over) k.tooltip(timed ? OrderTiming.summary(plan, plan.timeline(), false) : estimate);
        });
        k.icon(header.right(28), RtsIcons.Icon.CLOSE, zhEn("关闭", "Close"), events::close);

        boolean compact = b.h() < 368;
        int hero = compact ? 36 : Math.min(48, b.h() / 8);
        int art = 32;
        var item = data.item;
        k.paint(b.top(hero).left(art), (w, h, over) -> { if (over) k.ui.hoverItem(item, stack); });
        k.root.child(display(item, stack, art).pos(b.x(), b.y() + (hero - art) / 2));
        var title = b.top(hero).after(art + 8);
        boolean canSave = events.canSavePattern();
        var name = canSave ? title.before(30) : title;
        String hint = OrderMaterials.recipePolicy() + " · " + zhEn("可用 ", "Have ") + OrderMaterials.amount(item, data.stock);
        String product = RecipeLabels.name(item, stack);
        k.paint(name, (w, h, over) -> {
            if (over) k.ui.hoverItem(item, stack);
            strong(product, 0, 0, w, h / 2 + 1, 13, p.ink);
            text(hint, 0, h / 2, w, h / 2, 11, p.muted);
            if (over) k.tooltip(product + " · " + hint + (data.pin.isBlank() ? ""
                    : " · " + com.gtnhrts.client.RtsI18n.pinSummary(data.pin)));
        });
        if (canSave) k.icon(title.right(28), RtsIcons.Icon.PATTERN,
                zhEn("存为样板", "Save as pattern"), events::savePattern);
        b = b.below(hero + (compact ? 0 : 4));
        boolean fluid = TerminalCatalog.fluid(item);
        int hStep = compact ? 28 : 30;
        if (!compact) {
            k.paint(b.top(22), (w, h, over) -> text(
                    fluid ? zhEn("合成数量（L）", "Amount (L)") : zhEn("合成数量", "Quantity"), 0, 0, w, h, 13, p.ink));
            b = b.below(22);
        }
        var row = presets(k, b.top(hStep), item, plan, data.error.isEmpty() ? data.amount : 0, events::preset);
        owner = k.ui;
        stepper = row.move(k.window.x(), k.window.y());
        k.content(row.inset(hStep + 5, 0), (x,y,w,h,mx,my) -> {
            events.input(x,y,w,h,mx,my);
            if (quantityHint.visible(acceptsWheel(mx,my), System.nanoTime())) {
                com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedOutline(x,y,w,h,4,1,p.accent);
                k.tooltip(zhEn("滚轮改数量", "Scroll to adjust quantity") + " · " + stepHint(fluid));
            }
        });
        String tip = stepHint(fluid);
        k.button(row.left(hStep), "", RtsIcons.Icon.MINUS, Style.OUTLINE, tip, () -> events.adjust(-1));
        k.button(row.right(hStep), "", RtsIcons.Icon.PLUS, Style.OUTLINE, tip, () -> events.adjust(1));
        int group = stack == null ? 1 : Math.max(1, stack.getMaxStackSize());
        var split = data.error.isEmpty() ? OrderMaterials.split(data.amount, group, fluid) : data.error;
        b = b.below(hStep);
        k.paint(b.top(22), (w,h,over) -> {
            String label = data.error.isEmpty() ? "= " + split : data.error;
            text(label, 2, 0, w - 4, h, 11, data.error.isEmpty() ? p.muted : p.trmWarn());
            if (over) k.tooltip(label + " · " + tip);
        });
        b = b.below(22);

        var lines = OrderMaterials.rows(plan);
        var status = OrderMaterials.status(plan, data.unavailable || !data.error.isEmpty());
        boolean updating = plan != null && plan.targetCount != data.amount;
        boolean ready = !updating && status == OrderMaterials.Status.READY;
        String issue = OrderMaterials.issue(plan);
        int shortages = (int) lines.stream().filter(line -> line.missing() > 0).count();
        String outcome = switch (status) {
            case READY -> zhEn("材料齐全", "Ready");
            case CHECKING -> zhEn("正在核对材料和机器…", "Checking materials and machines…");
            case NO_DEVICE -> issue.isBlank() ? zhEn("缺少设备", "Missing machine") : issue;
            case SHORT -> shortages > 0 ? zhEn("缺 " + shortages + " 种材料",
                    shortages + (shortages == 1 ? " material missing" : " materials missing")) : issue;
            case UNAVAILABLE -> !data.error.isEmpty() ? data.error : !issue.isBlank() ? issue
                    : zhEn("暂时无法预览，请重新检查", "Preview unavailable. Try again.");
        };
        var state = b.top(compact ? 26 : 30);
        boolean retry = !ready && !updating && status != OrderMaterials.Status.CHECKING && data.amount > 0;
        var machine = updating ? null : RecipeStations.missing(plan);
        var space = retry ? state.before(32) : state;
        if (machine != null) k.icon(space.right(28), RtsIcons.Icon.PLUS, RecipeStations.hint(machine),
                () -> events.machine(machine));
        var info = machine == null ? space : space.before(32);
        k.paint(info, (w,h,over) -> {
            int color = switch (status) {
                case READY -> p.trmOk();
                case SHORT -> p.trmWarn();
                case NO_DEVICE -> p.trmDanger();
                default -> p.muted;
            };
            rect(0,0,w,h,4,com.gtnhrts.ui.theme.RtsTheme.withAlpha(color, .13f));
            drawSignal(status, 14, h / 2, color);
            strong(updating ? zhEn("上次数量 ", "Previous amount ") + OrderMaterials.amount(item, plan.targetCount)
                    : outcome, 28, 0, w - 32, h, 13, updating ? p.muted : color);
            if (ready && w > 190 && plan.stages.size() > 1) {
                right(plan.stages.size() + zhEn(" 道工序", " steps"), 112, 0, w - 118, h, 11, p.ink);
            }
            if (over) k.tooltip(timed ? OrderTiming.summary(plan, plan.timeline(), false)
                    : issue.isBlank() ? outcome : issue);
        });
        if (retry) k.icon(state.right(28), RtsIcons.Icon.REFRESH, zhEn("刷新设备并重新检查", "Refresh and check again"), events::retry);
        b = b.below(state.h() + 4);
        boolean valid = data.amount > 0 && data.error.isEmpty();
        boolean stacked = !data.editingQueue && b.w() < 358 && b.h() >= 140;
        int actionHeight = stacked ? 62 : compact ? 30 : 34;
        var actions = b.bottom(actionHeight);
        var table = b.above(actionHeight + 6);
        if (timed && table.h() >= 22 + 24 + UiDensity.current().line) {
            k.paint(table.top(21), (w,h,over) -> {
                text(OrderTiming.bottleneck(plan, plan.timeline()), 0, 0, w, h, 11, p.trmWarn());
                if (over) k.tooltip(OrderTiming.summary(plan, plan.timeline(), false));
            });
            table = table.below(22);
        }
        if (!lines.isEmpty() && table.h() > 36) materials(k, table, lines, updating || !valid ? null : plan, events);
        else if (table.h() >= 22 && ready)
            k.paint(table.top(26), (w,h,over) -> center(zhEn("无需额外材料", "No extra materials"),0,0,w,h,11,p.muted));

        if (data.editingQueue) {
            k.button(actions.cell(0, 2, 6), zhEn("取消", "Cancel"), Style.OUTLINE, events::close);
            k.button(actions.cell(1, 2, 6), zhEn("确认修改", "Apply"), RtsIcons.Icon.CHECK, Style.PRIMARY,
                    valid ? zhEn("更新该任务的数量", "Update queued order quantity") : data.error,
                    valid ? events::submit : null);
            return;
        }
        String startTip = !ready ? (!issue.isEmpty() ? issue : outcome)
                : data.busy ? zhEn("队列已有任务，将自动排到队尾", "Queue busy; appends to the end of the queue")
                : zhEn("立即开始合成", "Start crafting now");
        var edit = stacked ? actions.top(28) : actions.cell(0, 2, 6);
        var order = stacked ? actions.bottom(30) : actions.cell(1, 2, 6);
        boolean icons = edit.w() >= 198;
        k.button(edit.cell(0, 2, 6), zhEn("编辑样板", "Edit pattern"), icons ? RtsIcons.Icon.PATTERN : null, Style.OUTLINE,
                zhEn("指定当前做法和材料", "Edit method and materials for this item"), events::editPattern);
        k.button(edit.cell(1, 2, 6), zhEn("合成树", "Craft tree"), icons ? RtsIcons.Icon.TREE : null, Style.OUTLINE,
                zhEn("查看并调整整条合成链", "Open and adjust the full crafting tree"), valid ? events::openTree : null);
        queueButton(k, order.cell(0, 2, 6), valid ? events::enqueue : null, valid ? queueHint() : data.error);
        k.button(order.cell(1, 2, 6), zhEn("开始合成", "Start crafting"), icons ? RtsIcons.Icon.PLAY : null, Style.PRIMARY,
                startTip, valid && ready ? events::submit : null);
    }

    static String queueHint() {
        return zhEn("左键加入队尾 · Shift+左键置顶插队", "Left-click to append · Shift+left-click for first pending slot");
    }

    static String queued(boolean first) {
        return first ? zhEn("已置顶到待办首位", "First in pending queue") : zhEn("已加入队列", "Added to queue");
    }

    static void queueButton(CommanderWidgets k, CommanderBounds area, Runnable enqueue, String hint) {
        k.button(area, zhEn("加入队列", "Queue"), area.w() >= 94 ? RtsIcons.Icon.QUEUE_ADD : null, Style.OUTLINE,
                hint == null ? zhEn("排到队尾，不启动队列", "Append without starting the queue") : hint, enqueue);
    }

    private static void drawSignal(OrderMaterials.Status status, int x, int y, int color) {
        var icon = switch (status) {
            case READY -> RtsIcons.Icon.CHECK;
            case CHECKING -> RtsIcons.Icon.REFRESH;
            case NO_DEVICE -> RtsIcons.Icon.CLOSE;
            case SHORT -> RtsIcons.Icon.WARNING;
            case UNAVAILABLE -> RtsIcons.Icon.BAN;
        };
        if (status != OrderMaterials.Status.CHECKING || !com.gtnhrts.building.topdown.Config.isUiAnimationsEnabled()) {
            RtsIcons.draw(icon, x, y, 16, color);
            return;
        }
        org.lwjgl.opengl.GL11.glPushMatrix();
        try {
            org.lwjgl.opengl.GL11.glTranslatef(x, y, 0);
            org.lwjgl.opengl.GL11.glRotatef(System.currentTimeMillis() % 1000 * .36f, 0, 0, 1);
            RtsIcons.draw(icon, 0, 0, 16, color);
        } finally { org.lwjgl.opengl.GL11.glPopMatrix(); }
    }

    static String stepHint(boolean fluid) {
        return fluid ? zhEn("1 桶 = 1000 L · Shift 调 10 桶 · Ctrl 调 64 桶", "1 bucket = 1000 L · Shift 10 · Ctrl 64")
                : zhEn("每次 1 件 · Shift 调 10 件 · Ctrl 调 64 件", "1 item · Shift 10 · Ctrl 64");
    }

    private static void materials(CommanderWidgets k, CommanderBounds table, java.util.List<OrderMaterials.Line> lines,
                                  ProductionPlan plan, Events events) {
        int[] demands = new int[lines.size()];
        if (plan != null) {
            var totals = com.gtnhrts.production.recipe.ProductionQueue.childDemands(plan.rootTree);
            for (int i = 0; i < demands.length; i++) {
                var line = lines.get(i);
                if (line.making() > 0 || line.missing() > 0)
                    demands[i] = totals.getOrDefault(line.key(), 0);
            }
        }
        var p = k.colors;
        int column = Math.min(96, (table.w() - 9) / 5);
        String[] labels = {zhEn("需要", "Need"), zhEn("可用", "Have"), zhEn("还缺", "Short")};
        k.paint(table.top(22).before(9), (w,h,over) -> {
            text(zhEn("材料", "Material"), 4,0,w - 3*column - 4,h,11,p.muted);
            for (int i=0; i<3; i++) right(labels[i],w-(3-i)*column,0,column-4,h,11,p.muted);
        });
        int pitch = Math.min(UiDensity.current().line, Math.max(24,table.h() - 22));
        int art = Math.min(24,pitch - 6);
        k.virtualList("order_materials", table.below(22), lines.size(), pitch, art, i -> lines.get(i).key(), null, (i,w,h,over) -> {
            var line = lines.get(i);
            var key = line.key();
            if (over) rect(0,0,w,h,4,p.hover);
            rect(0,h-1,w,1,0,p.trmHairline());
            int ink = line.missing() > 0 ? p.trmWarn() : p.ink;
            int x = w - column * 3;
            boolean split = demands[i] > 0;
            text(RecipeLabels.name(key), art + 9, 0, x - art - (split ? 30 : 12), h, 13, ink);
            if (split) RtsIcons.draw(RtsIcons.Icon.PLUS, x - 12, h / 2, 14, p.accent);
            int need = line.needed() > 0 ? line.needed() : line.making();
            right(number(key, need, column), x, 0, column-4,h,11,p.ink);
            right(number(key, line.available(), column), x+column,0,column-4,h,11,p.ink);
            right(line.missing() > 0 ? number(key,line.missing(),column) : "–", x+2*column,0,column-4,h,11,
                    line.missing() > 0 ? p.trmWarn() : p.muted);
            if (over) {
                String note = RecipeLabels.name(key) + zhEn(" · 需要 ", " · Need ") + OrderMaterials.amount(key,need)
                        + zhEn(" · 可用 ", " · Have ") + OrderMaterials.amount(key, line.available());
                if (line.missing() > 0) note += zhEn(" · 还缺 ", " · Short ") + OrderMaterials.amount(key,line.missing());
                if (line.making() > 0) note += zhEn(" · 要合成 ", " · Make ") + OrderMaterials.amount(key,line.making());
                if (split) note += " · " + zhEn("左键", "Click to ") + OrderShortcuts.makeFirst(key, demands[i]);
                k.tooltip(note);
            }
        }, (i, mouse) -> {
            if (mouse == 0 && demands[i] > 0) events.makeFirst(lines.get(i).key());
        });
    }

    private static String number(ItemKey key, int count, int width) {
        String label = OrderMaterials.amount(key, count);
        return com.gtnhrts.ui.glass.RtsTrueTypeFont.regular(11).width(label) <= width - 4
                ? label : TerminalCatalog.badge(key, count);
    }
}
