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

    private CommanderBounds stepper;
    boolean onStepper(int x, int y) { return stepper != null && stepper.contains(x, y); }

    void build(CommanderWidgets k, Preview data, ItemStack stack, Events events) {
        var p = k.colors;
        var b = k.body;
        var header = k.header.inset(k.pad, 0);
        k.title(header.before(35), zhEn("合成预览", "Craft preview"));
        k.icon(header.right(28), RtsIcons.Icon.CLOSE, zhEn("关闭", "Close"), events::close);

        boolean compact = b.h() < 368;
        int hero = compact ? 36 : Math.min(68, b.h() / 8);
        int art = hero - 6;
        var item = data.item;
        k.root.child(display(item, stack, art).pos(b.x(), b.y() + 3));
        var title = b.top(hero).after(hero + 4);
        boolean canSave = data.lastRecipe != null;
        var name = canSave ? title.before(30) : title;
        k.paint(name, (w, h, over) -> {
            strong(item.displayName, 0, 0, w, h / 2 + 1, compact ? 14 : 17, p.ink);
            String hint = data.pin.isBlank() ? zhEn("可用 ", "Available ") + OrderMaterials.amount(item, data.stock)
                    : zhEn("已指定 ", "Using ") + data.pin;
            text(hint, 0, h / 2, w, h / 2, 11, p.muted);
            if (over) k.tooltip(item.displayName + " · " + hint);
        });
        if (canSave) k.icon(title.right(28), RtsIcons.Icon.PIN,
                zhEn("把上次的配方存为样板", "Save the last recipe as a pattern"), events::savePattern);
        b = b.below(hero + (compact ? 0 : 4));
        boolean fluid = TerminalCatalog.fluid(item);
        int hStep = compact ? 28 : 34;
        if (!compact) {
            k.paint(b.top(24), (w, h, over) -> text(fluid ? zhEn("合成数量（L）", "Amount (L)")
                    : zhEn("合成数量", "Quantity"), 0, 0, w, h, 13, p.ink));
            b = b.below(26);
        }
        var row = b.top(hStep);
        stepper = row.move(k.window.x(), k.window.y());
        k.content(row.inset(hStep + 5, 0), events::input);
        String tip = stepHint(fluid);
        k.button(row.left(hStep), "", RtsIcons.Icon.MINUS, Style.OUTLINE, tip, () -> events.adjust(-1));
        k.button(row.right(hStep), "", RtsIcons.Icon.PLUS, Style.OUTLINE, tip, () -> events.adjust(1));
        int group = stack == null ? 1 : Math.max(1, stack.getMaxStackSize());
        var split = data.error.isEmpty() ? OrderMaterials.split(data.amount, group, fluid) : data.error;
        b = b.below(hStep);
        k.paint(b.top(24), (w, h, over) -> center(split, 0, 0, w, h, 12, data.error.isEmpty() ? p.muted : p.trmWarn()));
        b = b.below(24);

        int actionHeight = compact ? 28 : 36;
        var actions = b.bottom(actionHeight);
        var state = b.above(actionHeight + 5).bottom(compact ? 22 : 30);
        var links = b.above(actionHeight + state.h() + 7).bottom(compact ? 24 : 32);
        var table = b.above(actionHeight + state.h() + links.h() + 11);
        var plan = data.plan;
        boolean ready = plan != null && plan.success;
        boolean blocked = plan != null && !plan.success;
        var lines = OrderMaterials.rows(plan);
        if (!lines.isEmpty() && table.h() > 40) {
            k.paint(table.top(22), (w, h, over) -> {
                text(zhEn("材料", "Materials"), 0, 0, w / 2, h, 12, p.muted);
                right(zhEn("需要", "Need"), w / 2, 0, w / 4 - 6, h, 12, p.muted);
                right(zhEn("可用", "Available"), w * 3 / 4, 0, w / 4 - 9, h, 12, p.muted);
            });
            int w = table.w() - 8;
            int h = Math.max(28, Math.min(40, (table.h() - 22) / 4));
            k.list(table.below(22), lines.size(), i -> line(k, lines.get(i), w, h));
        } else if (table.h() > 14) {
            String summary = blocked ? OrderMaterials.issue(plan) : ready ? zhEn("无需额外材料", "No extra materials")
                    : data.unavailable ? zhEn("暂时无法预览", "Preview unavailable") : zhEn("正在检查材料和机器…", "Checking supplies…");
            k.paint(table, (w, h, over) -> {
                center(summary, 0, 0, w, h, 12, blocked ? p.trmWarn() : p.muted);
                if (over) k.tooltip(summary);
            });
        }
        k.button(links.cell(0, 2, 5), zhEn("查看用料", "Materials"), null, Style.TEXT,
                zhEn("查看材料清单和合成树", "View materials and recipe tree"), data.amount > 0 ? events::inspect : null);
        k.button(links.cell(1, 2, 5), zhEn("选择配方", "Recipes"), null, Style.TEXT,
                zhEn("加入队列后选择配方", "Add to queue and choose recipes"), data.amount > 0 ? events::recipe : null);
        String issue = OrderMaterials.issue(plan);
        var hint = OrderMaterials.hint(plan);
        k.paint(state, (w, h, over) -> {
            if (ready) {
                strong(zhEn("材料齐全", "Ready"), 0, 0, w / 3, h, 12, p.trmOk());
                String detail = hint == null ? plan.stages.size() + zhEn(" 道工序", " steps")
                        : hint.batches() + zhEn(" 批 · 预计 ", " batches · ") + OrderMaterials.amount(item, hint.produced())
                        + (fluid ? "" : zhEn(" 件", " items"));
                right(detail, w / 3, 0, w * 2 / 3, h, 12, p.muted);
            } else if (blocked) {
                text(issue, 0, 0, w, h, 12, p.trmWarn());
                if (over) k.tooltip(issue);
            }
        });
        boolean valid = data.amount > 0;
        if (data.busy) {
            k.button(actions, zhEn("加入队列", "Add to queue"), null, Style.PRIMARY,
                    zhEn("当前任务结束后继续合成", "Craft after the current task"), valid ? () -> events.submit(true) : null);
        } else {
            k.button(actions.cell(0, 2, 7), zhEn("加入队列", "Add to queue"), null, Style.OUTLINE,
                    zhEn("Ctrl + 回车 · 稍后手动开始", "Ctrl + Enter · Start later"), valid ? () -> events.submit(false) : null);
            boolean retry = blocked || data.unavailable;
            String caption = retry ? zhEn("重新检查", "Recheck") : zhEn("开始合成", "Start");
            k.button(actions.cell(1, 2, 7), caption, null, Style.PRIMARY, ready ? zhEn("Shift + 回车", "Shift + Enter") : null,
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
