package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.ProductionHud;
import com.gtnhrts.production.execution.ProductionWork;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.HashMap;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect;

/** Per-panel visual state. Action feedback and confirmed receipts have separate clocks. */
final class ProductionFlow {
    private double displayed = -1;
    private long frame;
    private final Map<ItemKey, ItemStack> icons = new HashMap<>();
    private int run, received, added;
    private long pulseUntil, fractionAt;
    private double from = -1, to = -1;

    // Only interpolate between confirmed estimates. Never wrap an expired bar.
    private double stageProgress(double fraction, long now) {
        double shown = from + (to - from) * Math.min(1, Math.max(0, now - fractionAt) / 220.0);
        if (fraction == to) return shown;
        from = to < 0 || fraction < to ? fraction : shown;
        to = fraction;
        fractionAt = now;
        return from;
    }

    private String action, product;
    private long changedUntil, motion, lastAction;
    private TaskReport.State state;

    void reset() {
        action = product = null;
        changedUntil = motion = lastAction = 0;
        resetCycle();
    }

    private void resetCycle() {
        run = received = 0;
        displayed = -1;
        pulseUntil = 0;
        icons.clear();
        from = to = -1;
    }

    void receipt(ProductionWork work, long now, double x, double y, double width, double height) {
        if (run != work.runId() || received > work.received()) resetCycle();
        else if (run != 0 && received < work.received()) {
            added = work.received() - received;
            pulseUntil = now + 850;
        }
        run = work.runId();
        received = work.received();
        if (now < pulseUntil)
            drawRoundedRect(x - 3, y, width + 6, height, 3, RtsTheme.withAlpha(0x28da96, (pulseUntil - now) / 2600f));
    }

    String bonus(long now) {
        return now < pulseUntil ? "+" + ProductionCard.compact(added) : "";
    }

    private ItemStack icon(ItemKey key) {
        if (!icons.containsKey(key)) {
            if (icons.size() >= 64) icons.clear();
            icons.put(key, ItemKeyAdapter.toStack(key));
        }
        return icons.get(key);
    }

    void move(ProductionHud hud, RtsTheme.Palette p, double x, double y, double width, long now, boolean small) {
        var move = hud.move();
        var font = RtsTrueTypeFont.bold(small ? 10 : 11.5f);
        double line = y + (17 - font.height()) / 2;
        boolean active = hud.state() == TaskReport.State.WORKING;
        String label = move.route();
        String unit = move.fluid() ? " L" : "";
        boolean collection = move.phase() == ProductionHud.Phase.COLLECT;
        String amount = move.goal() <= 0 ? "" : move.done() + "/" + move.goal() + unit;
        String due = "";
        if (collection) {
            amount = zhEn("实收 ", "Got ") + move.done() + unit;
            due = zhEn("  应收 ", "  Due ") + move.goal() + unit;
            if (font.width(amount + due) > width * .58) {
                amount = zhEn("实收 ", "Got ") + ProductionCard.compact(move.done()) + unit;
                due = zhEn("  应收 ", "  Due ") + ProductionCard.compact(move.goal()) + unit;
            }
        } else if (font.width(amount) > width * .4) {
            amount = ProductionCard.compact(move.done()) + "/" + ProductionCard.compact(move.goal()) + unit;
        }
        double end = x + width - font.width(amount) - font.width(due);
        label = font.trimLabel(label, (float) Math.max(0, Math.min(width * .38, end - x - 40)));
        font.draw(label, x, line, p.trmAccentText());
        double left = x + font.width(label) + 6;
        if (move.item() != null) {
            var mc = Minecraft.getMinecraft();
            if (mc != null && icon(move.item()) != null) {
                LiquidWidgets.drawItemStack(mc, mc.fontRenderer, icon(move.item()), (int) left, (int) y, 16);
                left += 19;
            }
            font.draw(font.trimLabel(move.item().displayName, (float) Math.max(0, end - left - 4)), left, line, p.ink);
        }
        int green = p.dark ? 0xff79f4d3 : 0xff00685a;
        font.draw(amount, end, line, collection ? green : p.ink);
        if (collection) font.draw(due, x + width - font.width(due), line, p.muted);
        double fill = move.goal() <= 0 ? 0 : width * Math.min(1, (double) move.done() / move.goal());
        drawRoundedRect(x, y + 18, width, 3, 1.5, p.trmSegTrack());
        if (fill > 0) drawRoundedRect(x, y + 18, fill, 3, Math.min(1.5, fill / 2), p.trmOk());
        if (active && width - fill >= 8) {
            double phase = (now % 1450) / 1450d;
            double offset = fill + (width - fill - 8) * phase;
            drawRoundedRect(x + offset, y + 18, 8, 3, 1.5,
                    RtsTheme.withAlpha(p.trmAccentText(), (float) Math.sin(phase * Math.PI)));
        }
    }

    // Generic activity has no measured quantity.
    double action(ProductionHud hud, RtsTheme.Palette p, double x, double y, double w, double h, long now) {
        if (hud.work() == null && run != 0) resetCycle();
        if (hud.state() != TaskReport.State.WORKING && hud.state() != TaskReport.State.PAUSED
                || hud.orderTicks() == 0) return 0;
        if (hud.product().equals(product) && state == hud.state()) {
            if (!hud.action().equals(action)) changedUntil = now + 450;
            if (state == TaskReport.State.WORKING) motion += Math.min(100, Math.max(0, now - lastAction));
        } else changedUntil = 0;
        lastAction = now;
        product = hud.product();
        action = hud.action();
        state = hud.state();
        if (now < changedUntil) drawRoundedRect(x - 2, y, w + 4, h, 3,
                RtsTheme.withAlpha(p.trmAccentText(), (changedUntil - now) / 2400f));
        for (int i = 0; i < 3; i++) {
            float alpha = (float) (.55 + .35 * Math.cos(motion * Math.PI / 600 - i * 1.6));
            drawRoundedRect(x + i * 5, y + h / 2 - 1.5, 3, 3, 1.5, RtsTheme.withAlpha(p.trmAccentText(), alpha));
        }
        return 17;
    }

    void draw(ProductionCard card, RtsTheme.Palette p, double x, double y, double w, double h, boolean small, long now) {
        var work = card.hud().work();
        double elapsed = work.elapsed(now);
        boolean active = work.current(now) && (elapsed >= 0 ? work.advancing() : work.stageTicks() > 0);
        double ratio = elapsed >= 0 ? elapsed / work.cycleMs() : stageProgress(work.stageFraction(), now);
        if (elapsed >= 0) {
            from = to = -1;
            // Ease corrections to a real sample, but wrap immediately on an actual batch boundary.
            if (displayed >= 0 && now > frame && now - frame < 250 && Math.abs(ratio - displayed) < .65) {
                double predicted = displayed + (work.advancing() ? (now - frame) / work.cycleMs() : 0);
                ratio += (predicted - ratio) * Math.exp(-(now - frame) / 95.0);
            }
            displayed = ratio = Math.max(0, Math.min(1, ratio));
            frame = now;
        } else displayed = -1;
        double bar = Math.min(small ? 17 : 21, h - 2);
        drawRoundedRect(x, y, w, bar, 3, p.trmSegTrack());
        if (ratio > 0 && work.current(now)) {
            double fill = Math.min(w - 1, w * ratio);
            int green = RtsTheme.withAlpha(p.trmOk(), p.dark ? .42f : .24f);
            drawRoundedRect(x, y, fill, bar, Math.min(3, fill / 2), green);
            drawRoundedRect(x, y, fill, bar * .38, 1, 0x1428ff9e);
            if (active && fill > 3) drawRoundedRect(x + fill - 2, y + 1, 2, bar - 2, 1, 0xbb87f7ad);
        }

        var font = RtsTrueTypeFont.mono(w < 180 ? 9 : small ? 10.5f : 12, true);
        String clock = card.clock(now), total = card.batchTime();
        double line = y + (bar - font.height()) / 2;
        double totalX = x + w - 6 - font.width(total);
        // Anchor the slash even as trailing zeroes disappear. Reserve both digits after the point.
        double slot = font.width((long) (work.cycleMs() / 1000) + ".00s");
        int slash = clock.indexOf('/');
        double offset = Math.max(0, slot - font.width(clock.substring(0, slash)));
        double clockX = x + 6 + Math.min(offset, Math.max(0, totalX - x - 10 - font.width(clock)));
        font.draw(font.trim(clock, (float) (totalX - clockX - 3)), clockX, line, p.ink);
        font.draw(total, totalX, line, p.ink);
        if (ratio >= 0) {
            double n = card.number(now);
            String percent = (n < 0 ? "~" : "") + Math.round(100 * (n < 0 ? work.stageFraction() : n / work.cycleMs())) + "%";
            double l = clockX + font.width(clock) + 3;
            if (totalX - l > font.width(percent) + 6)
                font.drawCentered(percent, (l + totalX) / 2, line, p.ink);
        }

        double top = y + bar + 2, room = h - bar - 6;
        if (room < 13) return;
        var in = work.recipeInputs();
        var out = work.outputs().live() && !work.estimated() ? work.outputs() : work.recipeOutputs();
        int rows = Math.min(rows(work, w), Math.max(1, (int) (room / 13)));
        double step = room / rows;
        if (rows >= 2) {
            int inputs = Math.min(lines(in, w), Math.max(1, rows - 1 - (work.stock() != null ? 1 : 0)));
            column(in, in.live() ? zhEn("机内", "Stock") : zhEn("每次用", "Use"), x, top, w, inputs * step,
                    p.dark ? 0xffffd484 : 0xff92450b, small);
            top += inputs * step;
            rows -= inputs;
        }
        int outputs = Math.max(1, rows - (work.stock() != null ? 1 : 0));
        column(out, out.live() ? zhEn("本轮预计", "Expected") : zhEn("每次出", "Yield"), x, top, w, outputs * step, p.dark ? 0xff79f4d3 : 0xff00685a, small);
        if (rows > outputs) column(work.stock(), zhEn("机内", "Stock"), x, top + outputs * step, w, step, p.ink, small);
    }

    private static int lines(ProductionWork.Contents contents, double w) {
        return Math.max(1, Math.min(3, w >= 242 ? (contents.displaySize() + 1) / 2 : contents.displaySize()));
    }

    static int rows(ProductionWork work, double w) {
        return lines(work.recipeInputs(), w) + lines(work.outputs().live() && !work.estimated() ? work.outputs() : work.recipeOutputs(), w) + (work.stock() == null ? 0 : 1);
    }

    private void column(ProductionWork.Contents contents, String heading, double x, double y,
                        double w, double h, int color, boolean small) {
        var items = contents.items();
        var font = RtsTrueTypeFont.regular(small ? 10 : 11);
        var label = RtsTrueTypeFont.bold(small ? 10 : 11);
        boolean setting = contents.recipeCircuit() != null;
        int count = items.size() + (setting ? 1 : 0);
        int rows = Math.max(1, Math.min(count, (int) (h / 14)));
        double inset = label.width(heading) + 5;
        label.draw(heading, x, y + (h / rows - label.height()) / 2, color);
        if (items.isEmpty()) {
            font.draw("—", x + inset, y + (h - font.height()) / 2, color);
            return;
        }
        int columns = count > rows && w - inset > 122 ? 2 : 1;
        int visible = Math.min(count, rows * columns);
        double cellW = (w - inset) / columns, cellH = h / rows;
        int size = (int) Math.min(small ? 14 : 17, cellH - 1);
        var mc = Minecraft.getMinecraft();
        for (int i = 0; i < visible; i++) {
            boolean configured = setting && i == 0;
            var item = configured ? contents.recipeCircuit() : items.get(setting ? i - 1 : i);
            double left = x + inset + (i % columns) * cellW;
            double cy = y + (i / columns + .5) * cellH;
            var icon = icon(item.key());
            if (icon != null && mc != null)
                LiquidWidgets.drawItemStack(mc, mc.fontRenderer, icon, (int) left, (int) (cy - size / 2.0), size);
            String qty = (item.chance() ? "?" : "") + (item.fluid() ? String.format(java.util.Locale.ROOT, "%,d L", item.amount()) : "×" + item.amount());
            if (font.width(qty) > cellW * .51)
                qty = (item.chance() ? "?" : "") + ProductionCard.compact(item.amount()) + (item.fluid() ? "L" : "x");
            if (i == visible - 1 && visible < count) qty += " +" + (count - visible);
            double end = left + cellW - 2, start = left + (icon != null ? size + 3 : 0);
            double qtyX = end - font.width(qty);
            float space = (float) (qtyX - start - 3);
            String name = configured ? zhEn("配方电路 ", "Recipe #") + item.key().meta : item.name();
            if (configured && font.width(name) > space) name = zhEn("配方 #", "Cfg #") + item.key().meta;
            font.draw(font.trim(name, space), start, cy - font.height() / 2, color);
            font.draw(qty, qtyX, cy - font.height() / 2, color);
        }
    }
}
