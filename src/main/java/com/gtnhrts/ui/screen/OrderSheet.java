package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.ui.glass.RtsIcons;
import net.minecraft.item.ItemStack;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** The same order sheet is shown in the inventory split view and over NEI or a queue. */
final class OrderSheet {
    record Preview(ItemKey item, int amount, String error, ProductionPlan plan, boolean unavailable, boolean busy,
                   String pin, String lastRecipe, int stock) {}

    interface Events {
        void close();
        void adjust(int direction);
        void inspect();
        void recipe();
        void submit(boolean start);
        void retry();
        void savePattern();
        void input(int x, int y, int w, int h, int mx, int my);
    }

    static final String INPUT = "overlay_qty_input";
    private CommanderBounds stepper;
    private LiquidWidgets owner;

    void resetWheel() { stepper = null; owner = null; }

    boolean acceptsWheel(int x, int y) {
        if (!onStepper(x, y)) return false;
        int size = stepper.h();
        if (stepper.left(size).contains(x, y) || stepper.right(size).contains(x, y)) return true;
        return stepper.inset(size + 5, 0).contains(x, y) && INPUT.equals(owner.getFocusedInputId());
    }

    boolean onStepper(int x, int y) { return stepper != null && stepper.contains(x, y); }

    void build(CommanderWidgets k, Preview data, ItemStack stack, Events events) {
        var p = k.colors;
        var b = k.body;
        var header = k.header.inset(k.pad, 0);
        var plan = data.plan;
        boolean timed = plan != null && plan.success && !plan.stages.isEmpty();
        var heading = header.before(35);
        int titleWidth = Math.min(112, heading.w() / 2);
        k.title(timed ? heading.left(titleWidth) : heading, zhEn("合成预览", "Craft preview"));
        if (timed) k.paint(heading.after(titleWidth), (w, h, over) -> {
            String estimate = w < 84 ? "≈" + OrderTiming.duration(plan.timeline().remainingTicks())
                    : OrderTiming.estimate(plan.timeline(), false);
            right(estimate, 0, 0, w, h, 12, p.accent);
            if (over) k.tooltip(OrderTiming.summary(plan, plan.timeline(), false));
        });
        k.icon(header.right(28), RtsIcons.Icon.CLOSE, zhEn("关闭", "Close"), events::close);

        boolean compact = b.h() < 368;
        int hero = compact ? 36 : Math.min(48, b.h() / 8);
        int art = hero - 6;
        var item = data.item;
        k.root.child(display(item, stack, art).pos(b.x(), b.y() + 3));
        var title = b.top(hero).after(hero + 4);
        boolean canSave = data.lastRecipe != null;
        var name = canSave ? title.before(30) : title;
        k.paint(name, (w, h, over) -> {
            strong(item.displayName, 0, 0, w, h / 2 + 1, 14, p.ink);
            String hint = OrderMaterials.recipePolicy() + " · " + (data.pin.isBlank()
                    ? zhEn("可用 ", "Available ") + OrderMaterials.amount(item, data.stock)
                    : zhEn("已指定 ", "Using ") + data.pin);
            text(hint, 0, h / 2, w, h / 2, 11, p.muted);
            if (over) k.tooltip(item.displayName + " · " + hint);
        });
        if (canSave) k.icon(title.right(28), RtsIcons.Icon.PIN,
                zhEn("把上次的配方存为样板", "Save the last recipe as a pattern"), events::savePattern);
        b = b.below(hero + (compact ? 0 : 4));
        boolean fluid = TerminalCatalog.fluid(item);
        int hStep = compact ? 28 : 30;
        if (!compact) {
            k.paint(b.top(22), (w, h, over) -> {
                text(fluid ? zhEn("合成数量（L）", "Amount (L)") : zhEn("合成数量", "Quantity"), 0, 0, w / 2, h, 12, p.ink);
                if (INPUT.equals(k.ui.getFocusedInputId()))
                    right(zhEn("滚轮调数", "Scroll to adjust"), w / 2, 0, w / 2, h, 11, p.accent);
            });
            b = b.below(22);
        }
        var row = b.top(hStep);
        owner = k.ui;
        stepper = row.move(k.window.x(), k.window.y());
        k.content(row.inset(hStep + 5, 0), events::input);
        String tip = stepHint(fluid);
        k.button(row.left(hStep), "", RtsIcons.Icon.MINUS, Style.OUTLINE, tip, () -> events.adjust(-1));
        k.button(row.right(hStep), "", RtsIcons.Icon.PLUS, Style.OUTLINE, tip, () -> events.adjust(1));
        int group = stack == null ? 1 : Math.max(1, stack.getMaxStackSize());
        var split = data.error.isEmpty() ? OrderMaterials.split(data.amount, group, fluid) : data.error;
        b = b.below(hStep);
        k.paint(b.top(24), (w, h, over) -> {
            boolean active = compact && INPUT.equals(k.ui.getFocusedInputId()) && data.error.isEmpty();
            int hint = active ? 92 : 0;
            center(split, 0, 0, w - hint, h, 12, data.error.isEmpty() ? p.muted : p.trmWarn());
            if (active) right(zhEn("滚轮调数", "Scroll to adjust"), w - hint, 0, hint, h, 11, p.accent);
            if (over) k.tooltip(split);
        });
        b = b.below(24);

        boolean stacked = !data.busy && b.w() < 256 && b.h() >= 184;
        int actionHeight = stacked ? 60 : compact ? 28 : 32;
        var actions = b.bottom(actionHeight);
        var state = b.above(actionHeight + 5).bottom(compact ? 22 : 30);
        var links = b.above(actionHeight + state.h() + 7).bottom(compact ? 24 : 32);
        var table = b.above(actionHeight + state.h() + links.h() + 11);
        boolean ready = plan != null && plan.success;
        boolean ownLine = timed && table.h() >= 76;
        if (ownLine) {
            k.paint(table.top(21), (w,h,over) -> {
                text(OrderTiming.bottleneck(plan, plan.timeline()), 0, 0, w, h, 11, p.trmWarn());
                if (over) k.tooltip(OrderTiming.summary(plan, plan.timeline(), false));
            });
            table = table.below(22);
        }
        boolean blocked = plan != null && !plan.success;
        var lines = OrderMaterials.rows(plan);
        if (!lines.isEmpty() && table.h() > 40) {
            k.paint(table.top(22), (w, h, over) -> {
                text(zhEn("材料", "Materials"), 0, 0, w / 2, h, 12, p.muted);
                right(zhEn("需要", "Need"), w / 2, 0, w / 4 - 6, h, 12, p.muted);
                right(zhEn("可用", "Available"), w * 3 / 4, 0, w / 4 - 9, h, 12, p.muted);
            });
            int w = table.w() - 8;
            int h = 28;
            k.list(table.below(22), lines.size(), i -> line(k, lines.get(i), w, h));
        } else if (!blocked && !ready && table.h() > 14 && data.error.isEmpty()) {
            String summary = data.unavailable ? zhEn("暂时无法预览", "Preview unavailable") : zhEn("检查中…", "Checking…");
            k.paint(table.top(24), (w, h, over) -> {
                center(summary, 0, 0, w, h, 12, p.muted);
                if (over) k.tooltip(summary);
            });
        }
        int reviewWidth = Math.min(links.w() - 78, Math.max(148, links.w() / 2));
        k.button(links.left(reviewWidth), zhEn("核对用料（不下单）", "Review (no order)"), null, Style.TEXT,
                zhEn("查看材料清单和合成树", "View materials and recipe tree"), data.amount > 0 ? events::inspect : null);
        k.button(links.after(reviewWidth + 4), zhEn("选择配方", "Recipes"), null, Style.TEXT,
                zhEn("加入队列后选择配方", "Add to queue and choose recipes"), data.amount > 0 ? events::recipe : null);
        String issue = OrderMaterials.issue(plan);
        var hint = OrderMaterials.hint(plan);
        k.paint(state, (w, h, over) -> {
            if (ready) {
                strong(zhEn("材料齐全", "Ready"), 0, 0, w / 3, h, 12, p.trmOk());
                if (timed && over) k.tooltip(OrderTiming.summary(plan, plan.timeline(), false));
                if (timed && !ownLine && (hint == null || hint.produced() == data.amount)) {
                    right(OrderTiming.bottleneck(plan, plan.timeline()), w / 3, 0, w * 2 / 3, h, 11, p.trmWarn());
                    return;
                }
                if (hint == null ? plan.stages.size() < 2 : hint.produced() == data.amount) return;
                String detail = hint == null ? plan.stages.size() + zhEn(" 道工序", plan.stages.size() == 1 ? " step" : " steps")
                        : hint.batches() + zhEn(" 批 · 预计 ", hint.batches() == 1 ? " batch · " : " batches · ") + OrderMaterials.amount(item, hint.produced())
                        + (fluid ? "" : zhEn(" 件", hint.produced() == 1 ? " item" : " items"));
                right(detail, w / 3, 0, w * 2 / 3, h, 12, p.muted);
            } else if (blocked) {
                text(issue, 0, 0, w, h, 12, p.trmWarn());
                if (over) k.tooltip(issue);
            }
        });
        boolean valid = data.amount > 0;
        if (data.busy) {
            k.button(actions, zhEn("排入队列末尾", "Add to end of queue"), null, Style.PRIMARY,
                    zhEn("当前任务结束后继续合成", "Craft after the current task"), valid ? () -> events.submit(true) : null);
        } else {
            var later = stacked ? actions.top(28) : actions.cell(0, 2, 4);
            var start = stacked ? actions.bottom(28) : actions.cell(1, 2, 4);
            k.button(later, zhEn("加入队列（暂不开始）", "Queue for later"), null, Style.OUTLINE,
                    zhEn("Ctrl + 回车 · 稍后手动开始", "Ctrl + Enter · Start later"), valid ? () -> events.submit(false) : null);
            boolean retry = blocked || data.unavailable;
            String caption = retry ? zhEn("重新检查", "Recheck") : zhEn("立即开始合成", "Start crafting now");
            k.button(start, caption, null, Style.PRIMARY, ready ? zhEn("Shift + 回车", "Shift + Enter") : null,
                    !valid ? null : retry ? events::retry : ready ? () -> events.submit(true) : null);
        }
    }

    static String stepHint(boolean fluid) {
        return fluid ? zhEn("1 桶 = 1000 L · Shift 调 10 桶 · Ctrl 调 64 桶", "1 bucket = 1000 L · Shift 10 · Ctrl 64")
                : zhEn("每次 1 件 · Shift 调 10 件 · Ctrl 调 64 件", "1 item · Shift 10 · Ctrl 64");
    }

    static IWidget line(CommanderWidgets k, OrderMaterials.Line line, int width, int height) {
        var p = k.colors;
        var key = line.key();
        int icon = height - 7;
        var button = k.action(width, height, (w, h, over) -> {
            if (over) rect(0, 0, w, h, 4, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            int ink = line.missing() > 0 ? p.trmWarn() : p.ink;
            String needed = line.needed() > 0 ? OrderMaterials.amount(key, line.needed())
                    : zhEn("合成 ", "Make ") + OrderMaterials.amount(key, line.making());
            text(key.displayName, icon + 5, 0, w / 2 - icon - 5, h, 12, ink);
            right(needed, w / 2, 0, w / 4 - 2, h, 12, ink);
            right(OrderMaterials.amount(key, line.available()), w * 3 / 4, 0, w / 4, h, 12, ink);
            if (over) {
                String note = key.displayName + " · " + needed;
                if (line.missing() > 0) note += zhEn(" · 还缺 ", " · Missing ") + OrderMaterials.amount(key, line.missing());
                if (line.making() > 0 && line.needed() > 0)
                    note += zhEn(" · 还要合成 ", " · Also craft ") + OrderMaterials.amount(key, line.making());
                k.tooltip(note);
            }
        }, null);
        return button.child(display(key, ItemKeyAdapter.toStack(key), icon).pos(0, 3));
    }
}
