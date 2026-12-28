package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import java.util.List;
import java.util.function.Supplier;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** OrderBoard overview. General R2 tasks are not production orders or order history. */
public final class HomePage extends ShelfPage {
    private boolean history;
    private Supplier<List<TaskView>> source = List::of;
    void source(Supplier<List<TaskView>> tasks) { source = tasks; }
    @Override public boolean tick(long now) { return now % 10 == 0; }
    @Override public PageId page() { return CommanderNavigation.HOME; }
    @Override public String titleKey() { return "rts.ui.commander.home"; }
    @Override public int order() { return 0; }
    void history(boolean value) { history = value; }

    @Override void render(CommanderWidgets k, PageFrame frame) {
        Rect b = frame.bounds();
        boolean tabbed = b.w() < 636 || b.h() < 260;
        double tab = Math.min(144, (b.w() - 104) / 2), bar = b.h() < 260 ? 22 : 30;
        k.button("home:queue", "rts.ui.commander.queue", new Rect(b.x(), b.y(), tab, bar), !history);
        k.button("home:history", "rts.ui.commander.history", new Rect(b.x() + tab + 3, b.y(), tab, bar), history);
        k.button("allTasks", "rts.ui.commander.allTasks", new Rect(b.x() + b.w() - 94, b.y(), 94, bar), false);
        double y = b.y() + bar + 5, space = b.h() - bar - 5;
        double height = history ? space : Math.max(90, Math.min(space - 68, space * .61));
        double left = tabbed || history ? b.w() : Math.floor((b.w() - 8) * .55);
        var tasks = source.get();
        if (!history) card(k, new Rect(b.x(), y, left, height), false, tasks);
        if (history || !tabbed) {
            double offset = history ? 0 : left + 8;
            card(k, new Rect(b.x() + offset, y, b.w() - offset, height), true, tasks);
        }
        if (history) return;
        Rect quick = new Rect(b.x(), y + height + 7, b.w(), space - height - 7);
        k.panel(quick);
        double header = quick.h() < 85 ? 24 : 34;
        title(k, quick, "QUEUE_ADD", "quick", header);
        double gap = 6, width = (quick.w() - 20 - gap * 2) / 3;
        double top = quick.y() + header + 2, h = Math.min(40, quick.h() - header - 10);
        k.button("search", "rts.ui.commander.search", new Rect(quick.x() + 10, top, width, h), false);
        k.button("survey", "rts.ui.commander.survey", new Rect(quick.x() + 10 + width + gap, top, width, h), false);
        k.button("tab:storage", "rts.ui.commander.catalog", new Rect(quick.x() + 10 + (width + gap) * 2, top, width, h), false);
        if (quick.h() >= 116) {
            k.label("rts.ui.commander.hint.survey", new Rect(quick.x() + 12, top + h + 6, quick.w() - 24, 20), TEXT_MUTED, 1, TextAlign.LEFT);
        }
    }
    private void card(CommanderWidgets k, Rect r, boolean recent, List<TaskView> tasks) {
        k.panel(r);
        double bar = r.h() < 125 ? 24 : 36;
        title(k, r, recent ? "CLOCK" : "LIST", recent ? (history ? "allHistory" : "recent") : "queue", bar);
        k.canvas.fillRect(new Rect(r.x() + 10, r.y() + bar, r.w() - 20, 1), k.ink(BORDER));
        int rows = 0;
        for (TaskView task : tasks) {
            if (task.state().isTerminal() != recent) continue;
            if (bar + (rows + 1) * 30 + 4 > r.h()) break;
            Rect row = new Rect(r.x() + 8, r.y() + bar + 3 + rows++ * 30, r.w() - 16, 28);
            if (k.target((recent ? "past:" : "task:") + task.id().canonical(), row, task.spec().titleKey())) {
                k.canvas.fillRoundRect(row, k.ink(BG_PANEL_ALT), 4);
            }
            k.label(task.spec().titleKey(), new Rect(row.x() + 4, row.y(), row.w() * .56, row.h()), TEXT, 1, TextAlign.LEFT);
            String progress = task.progress().total() > 0 ? "  " + task.progress().done() + "/" + task.progress().total() : "";
            k.label("rts.ui.tasks.status." + task.state() + progress,
                    new Rect(row.x() + row.w() * .6, row.y(), row.w() * .39, row.h()),
                    task.failure() != null ? DANGER : ACCENT, 1, TextAlign.RIGHT);
        }
        if (rows > 0) return;
        double center = r.y() + (r.h() + bar) / 2;
        if (r.h() > 138) {
            double size = Math.min(52, (r.h() - bar) * .31);
            k.icon(recent ? "CLOCK" : "CRAFTING", new Rect(r.x(), center - size - 7, r.w(), size), size, TEXT_MUTED);
            center += 10;
        }
        k.label(recent ? "rts.ui.tasks.empty.history" : "rts.ui.tasks.empty.noTasks",
                new Rect(r.x() + 6, center - 14, r.w() - 12, 18), TEXT_MUTED, 1.1, TextAlign.CENTER);
        if (!recent) k.button("tab:rts.recipe.patterns", "rts.ui.commander.choose", new Rect(r.x() + (r.w() - 150) / 2, center + 7, 150, 23), false);
    }
    private void title(CommanderWidgets k, Rect r, String icon, String name, double h) {
        k.icon(icon, new Rect(r.x() + 6, r.y(), 26, h), 16, ACCENT);
        k.label("rts.ui.commander." + name, new Rect(r.x() + 36, r.y(), r.w() - 42, h), TEXT, 1.2, TextAlign.LEFT);
    }
}
