package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.ProductionHud;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.function.ToDoubleFunction;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** The order and current machine have separate counters and clocks. */
record ProductionCard(ProductionHud hud, String count, String operation, String orderTime, String batchTime) {
    static final int WIDTH = 296;
    static final int COMPACT = 92, HEIGHT = 116;
    static final int MIN_PROCESS = 56;

    int textHeight(boolean compact, double width) {
        if (hud.work() == null) return hud.move() != null ? (compact ? 62 : 76) : compact ? 38 : 54;
        int rows = ProductionFlow.rows(hud.work(), width - (compact ? 14 : 24));
        return (compact ? COMPACT : HEIGHT) + (compact ? 16 : 19) + Math.max(0, rows - 2) * (compact ? 15 : 17)
                + (hud.move() != null ? 24 : detail() ? 15 : 0);
    }

    private boolean detail() {
        return hud.work() != null && !hud.action().equals(zhEn("正在加工", "Processing"))
                && !hud.action().equals(zhEn("已暂停 · 正在加工", "Paused · Processing"))
                && !hud.action().isBlank();
    }

    static ProductionCard of(ProductionHud h) {
        String count = h.goal() <= 0 ? "" : h.received() + " / " + h.goal() + (h.fluid() ? " L" : "");
        String order = h.orderTicks() > 0 ? "~" + time(h.orderTicks())
                : h.orderTicks() < 0 && h.state() == TaskReport.State.WORKING && (h.goal() == 0 || h.received() < h.goal())
                ? "~…" : "";
        var work = h.work();
        if (work == null) return new ProductionCard(h, count, h.action(), order, "");
        String unit = h.batchFluid() ? " L" : "";
        String received = zhEn("实收 ", "Got ") + work.received() + unit + zhEn("   应收 ", "   Due ") + work.goal() + unit;
        if (h.goal() == work.goal() && h.received() == work.received() && h.fluid() == h.batchFluid()
                && !work.recipeOutputs().items().isEmpty()
                && h.product().equals(work.recipeOutputs().items().get(0).name())) count = "";
        String batch = work.batches() + "x " + (work.elapsedMs() < 0 ? "~" : "") + seconds(work.totalMs());
        return new ProductionCard(h, count, received, order, batch);
    }

    private static String join(String a, String b) { return a.isEmpty() ? b : b.isEmpty() ? a : a + "   " + b; }

    String title() { return join(join(hud.product(), count), orderTime); }
    String subtitle() {
        if (hud.work() == null) return join(hud.machine(), operation);
        var work = hud.work();
        return join(join(hud.machine(), work.outputs().items().get(0).name()),
                join(operation, join(clock(work.observedMs()), batchTime)));
    }

    static String seconds(double ms) {
        long hundredths = Math.round(ms / 10);
        if (hundredths == 0 && ms > 0) return "<0.01s";
        long part = hundredths % 100;
        return hundredths / 100 + (part == 0 ? "" : "." + (part % 10 == 0 ? Long.toString(part / 10) : two(part))) + "s";
    }

    String clock(long now) {
        var work = hud.work();
        double elapsed = number(now);
        return (elapsed < 0 ? "—/~" : (work.estimated() ? "~" : "") + seconds(elapsed) + "/") + seconds(work.cycleMs());
    }

    double number(long now) {
        var work = hud.work();
        if (!work.current(now)) return -1;
        long at = work.observedMs() + (now - work.observedMs()) / 250 * 250;
        double value = work.elapsed(at);
        return value < 0 ? -1 : Math.floor(value / 50) * 50;
    }

    static String time(long ticks) {
        if (ticks < 1200) return seconds(ticks * 50.0);
        long minutes = ticks / 1200;
        if (minutes >= 1440) return minutes / 1440 + "d";
        long rest = minutes >= 60 ? minutes % 60 : ticks / 20 % 60;
        return minutes >= 60 ? minutes / 60 + "h" + (rest == 0 ? "" : two(rest) + "m")
                : minutes + "m" + (rest == 0 ? "" : two(rest) + "s");
    }

    private static String two(long value) { return value < 10 ? "0" + value : Long.toString(value); }

    static String compact(int value) {
        if (value < 10000) return Integer.toString(value);
        int unit = value >= 1000000000 ? 1000000000 : value >= 1000000 ? 1000000 : 1000;
        int tenth = value % unit / (unit / 10);
        return (value % unit == 0 ? "" : "~") + value / unit + (tenth == 0 || value / unit >= 100 ? "" : "." + tenth)
                + (unit == 1000000000 ? "B" : unit == 1000000 ? "M" : "k");
    }

    record Fit(String count, String operation, String orderTime, String batchTime, double column) {}

    Fit fit(double width, ToDoubleFunction<String> measure) {
        String quantity = count, detail = operation;
        double column = orderTime.isEmpty() ? 0 : measure.applyAsDouble(orderTime) + 7;
        if (!count.isEmpty() && hud.goal() > 0 && width - column - measure.applyAsDouble(count) < 72)
            quantity = compact(hud.received()) + "/" + compact(hud.goal()) + (hud.fluid() ? "L" : "");
        var work = hud.work();
        if (work != null && width - measure.applyAsDouble(detail) < 160)
            detail = compact(work.received()) + "/" + compact(work.goal()) + (hud.batchFluid() ? "L" : "");
        return new Fit(quantity, detail, orderTime, batchTime, column);
    }

    private String actionText(RtsTrueTypeFont font, double space) {
        String text = hud.action();
        if (font.width(text) <= space) return text;
        int end = text.endsWith(" L") ? text.length() - 2 : text.length();
        int split = text.lastIndexOf(' ', end - 1);
        if (split > 0 && Character.isDigit(text.charAt(end - 1))) {
            int gap = text.lastIndexOf(" · ");
            if (gap > 0 && gap < split && split - gap < 10) split = gap;
            String amount = text.substring(split);
            if (font.width(amount) + 24 < space)
                return font.trim(text.substring(0, split), (float) (space - font.width(amount))) + amount;
        }
        return font.trim(text, (float) space);
    }

    void draw(RtsTheme.Palette p, double x, double y, double w, double h, ProductionFlow flow, long now) {
        boolean processing = hud.work() != null;
        boolean small = h < textHeight(false, w) || w < 235;
        boolean tiny = w < 180 || processing && h < COMPACT;
        double pad = small ? 7 : 12;
        var title = RtsTrueTypeFont.bold(tiny ? 10 : small ? 12 : 14);
        var body = RtsTrueTypeFont.regular(tiny ? 10 : small ? 11.5f : 13);
        double width = w - pad * 2;
        var fit = fit(width, s -> Math.max(title.width(s), body.width(s)));
        double left = x + pad, right = left + width;
        boolean moving = hud.move() != null && h >= 60;
        double header = processing ? Math.min(h * .52, tiny ? 32 : small ? 36 : 46) : moving ? h - 26 : h;
        double first = y + header * .29 - title.height() / 2;
        double second = y + header * .74 - body.height() / 2;
        double countX = right - fit.column - title.width(fit.count);
        String paused = (processing || moving) && hud.state() == TaskReport.State.PAUSED
                ? zhEn("暂停", "Paused") : "";
        double tag = paused.isEmpty() ? 0 : body.width(paused) + 6;
        if (tag > 0) body.draw(paused, left, first, p.trmWarn());
        title.draw(title.trimLabel(hud.product(), (float) Math.max(0, countX - left - tag - 5)), left + tag, first, p.ink);
        title.draw(fit.count, countX, first, p.ink);
        title.draw(fit.orderTime, right - title.width(fit.orderTime), first, p.trmAccentText());

        if (!processing) {
            if (moving) {
                var move = hud.move();
                String context = !hud.machine().isEmpty() ? hud.machine() : switch (move.phase()) {
                    case STORE -> zhEn("整理背包", "Making room");
                    case FETCH -> zhEn("从库存取出", "From storage");
                    case SEARCH -> zhEn("未找到足量材料，正在查找", "Looking for missing materials");
                    case COLLECT -> zhEn("核对产出", "Checking output");
                    case CRAFT -> zhEn("工作台", "Workbench");
                    case LOAD -> zhEn("准备投料", "Preparing inputs");
                };
                String note = hud.power();
                if (note.isEmpty() && move.goal() > move.done()) {
                    String todo = switch (move.phase()) {
                        case STORE -> zhEn("待腾空 ", "Slots needed ");
                        case FETCH, SEARCH -> zhEn("待取 ", "To fetch ");
                        case COLLECT -> zhEn("待收 ", "To collect ");
                        case CRAFT -> zhEn("待合成 ", "To craft ");
                        case LOAD -> zhEn("待投 ", "To load ");
                    };
                    note = todo + compact(move.goal() - move.done()) + (move.fluid() ? " L" : "");
                }
                body.draw(body.trimLabel(context, (float) Math.max(0, width - body.width(note) - 5)), left, second, p.ink);
                body.draw(note, right - body.width(note), second, p.muted);
                flow.move(hud, p, left, y + header, width, now, small);
                return;
            }
            double inset = flow.action(hud, p, left, second, width, body.height(), now);
            left += inset;
            width -= inset;
            boolean alert = hud.state() == TaskReport.State.HELD || hud.state() == TaskReport.State.FAILED;
            String name = body.trimLabel(hud.machine(), (float) Math.max(width * .26, width - body.width(operation) - 6));
            body.draw(name, left, second, p.ink);
            String detail = actionText(body, width - (name.isBlank() ? 0 : body.width(name) + 6));
            body.draw(detail, name.isBlank() ? left : right - body.width(detail), second, alert ? p.trmDanger() : p.ink);
            return;
        }

        var work = hud.work();
        long remaining = work.elapsedMs() >= 0 ? hud.batchTicks() : work.stageTicks();
        String eta = remaining > 0 && work.current(now) ? "~" + time(remaining) : "~…";
        String power = hud.power();
        if (body.width(power) > width * .5 && power.contains(" · ")) power = power.substring(power.indexOf(" · ") + 3);
        body.draw(body.trimLabel(hud.machine(), (float) Math.max(0, width - body.width(power) - 6)), left, second, p.ink);
        body.draw(power, right - body.width(power), second, p.trmAccentText());
        if (h - header >= 37) {
            var line = RtsTrueTypeFont.bold(small ? 10 : 11.5f);
            String unit = hud.batchFluid() ? " L" : "";
            String got = zhEn("实收 ", "Got ") + work.received() + unit;
            String due = zhEn("应收 ", "Due ") + work.goal() + unit;
            if (line.width(got + due + eta) + 32 > width) {
                got = zhEn("实收 ", "Got ") + compact(work.received()) + unit;
                due = zhEn("应收 ", "Due ") + compact(work.goal()) + unit;
                eta = "";
            }
            double row = y + header, etaX = right - line.width(eta);
            double dueX = etaX - (eta.isEmpty() ? 0 : 10) - line.width(due);
            double gotX = dueX - 10 - line.width(got);
            var outputs = work.recipeOutputs().items();
            String output = outputs.isEmpty() ? "" : outputs.get(0).name();
            if (output.equals(hud.product())) output = zhEn("加工中", "Running");
            flow.receipt(work, now, gotX, row, line.width(got), line.height());
            String bonus = flow.bonus(now);
            double limit = gotX - 5;
            if (!bonus.isEmpty() && limit - line.width(bonus) > left + 40) {
                limit -= line.width(bonus) + 4;
                line.draw(bonus, limit, row, p.dark ? 0xff79f4d3 : 0xff00685a);
            }
            if (limit > left + 7) line.draw(line.trimLabel(output, (float) (limit - left)), left, row, p.muted);
            line.draw(got, gotX, row, p.dark ? 0xff79f4d3 : 0xff00685a);
            line.draw(due, dueX, row, p.muted);
            line.draw(eta, etaX, row, p.trmAccentText());
            header += small ? 16 : 19;
        }
        if (moving && h - header >= 47) {
            flow.move(hud, p, left, y + header, width, now, small);
            header += 24;
        } else if (detail() && h - header >= 38) {
            var line = RtsTrueTypeFont.regular(small ? 10 : 11);
            double inset = flow.action(hud, p, left, y + header, width, line.height(), now);
            line.draw(actionText(line, width - inset), left + inset, y + header,
                    hud.state() == TaskReport.State.HELD ? p.trmDanger() : p.ink);
            header += 15;
        }
        flow.draw(this, p, left, y + header, width, h - header, small, now);
    }
}
