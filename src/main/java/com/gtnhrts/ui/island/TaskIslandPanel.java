package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.ArrayList;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect;

/** One surface for the goal, current step, guidance, notifications and controls. */
final class TaskIslandPanel {
    private TaskReport report;
    private List<List<TaskPanelText.Line>> pages = List.of();
    private int page, maxLines;
    private double lastWidth;
    static final int MIN_HEIGHT = 74; // header + one line + footer
    private static final int HEADER = 31;
    private boolean minimized, compact, visible;
    private TaskHudDetails details = TaskHudDetails.EMPTY;
    private String stages = "";
    private String notice = "";
    private String noticeTone = "info";
    private double left, top, width, height;

    void reset() {
        visible = false;
        minimized = false;
        report = null;
        details = TaskHudDetails.EMPTY;
        pages = List.of();
        page = 0;
    }

    void hide() { visible = false; }

    double prepare(MuoniumIslandBridge.RtsSummarySnapshot summary, TaskHudDetails currentDetails,
                   IslandLayout.Slot slot, String message, String tone) {
        TaskReport current = summary.report;
        double w = slot.width(), available = slot.availableHeight();
        var font = RtsTrueTypeFont.regular(11.5f);
        if (report == null || !current.task().equals(report.task()) || current.state() != report.state()) {
            minimized = false;
            page = 0;
        }
        compact = available < MIN_HEIGHT;
        notice = message.equals(current.reason()) || message.equals(current.step()) ? "" : message;
        noticeTone = tone;
        if (available < MIN_HEIGHT + 17 && !compact && !minimized) notice = "";
        int noticeHeight = notice.isEmpty() ? 0 : 17;
        int limit = Math.max(1, Math.min(current.alert() ? 6 : 3, (int) ((available - HEADER - 26 - noticeHeight) / 17)));
        if (!current.equals(report) || !currentDetails.equals(details) || lastWidth != w || limit != maxLines
                || !summary.stages.equals(stages)) {
            if (report != null && !report.step().equals(current.step())) page = 0;
            var extra = new ArrayList<>(currentDetails.lines());
            double room = titleRoom(current, summary.stages, w);
            if (RtsTrueTypeFont.bold(12.5f).width(current.task()) > room)
                extra.add(0, new TaskPanelText.Line(TaskPanelText.Field.TARGET, current.task()));
            if (RtsTrueTypeFont.bold(10.5f).width(currentDetails.action()) > w - 110)
                extra.add(new TaskPanelText.Line(TaskPanelText.Field.KEYS, currentDetails.action()));
            pages = TaskPanelText.pages(current, extra, limit, w - 73, font::width);
            page = Math.min(page, pages.size() - 1);
            report = current;
            details = currentDetails;
            stages = summary.stages;
            lastWidth = w;
            maxLines = limit;
        }
        left = slot.x();
        top = slot.y();
        width = w;
        height = minimized || compact ? 38 : HEADER + 17 * pages.get(page).size() + noticeHeight + 26;
        visible = true;
        return height;
    }

    private static double titleRoom(TaskReport report, String stages, double w) {
        var small = RtsTrueTypeFont.bold(10.5f);
        return Math.max(1, w - small.width(report.state().label()) - 75 - small.width(stages));
    }

    void draw(MuoniumIslandBridge.RtsSummarySnapshot summary) {
        double x = left, y = top, w = width, h = height;
        var pal = RtsTheme.resolvedPalette();
        int accent = report.stopped() ? pal.trmDanger() : report.alert() ? pal.trmWarn() : pal.trmOk();
        int bg = RtsTheme.withAlpha(pal.trmSurface(), .97f);
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, Math.min(14, h / 2), bg, bg,
                RtsTheme.withAlpha(accent, .53f), 1, .32f, 13, 3, 0, -1);
        var title = RtsTrueTypeFont.bold(12.5f);
        var body = RtsTrueTypeFont.regular(11.5f);
        var small = RtsTrueTypeFont.bold(10.5f);
        boolean folded = minimized || compact;
        double cy = y + (folded ? 19 : 16);
        String label = report.state().label();
        double tag = small.width(label) + 16;
        drawRoundedRect(x + 10, cy - 10, tag, 20, 6, RtsTheme.withAlpha(accent, .14f));
        small.drawCentered(label, x + 10 + tag / 2, cy - small.height() / 2, accent);
        if (!summary.stages.isEmpty()) {
            small.draw(summary.stages, x + w - 34 - small.width(summary.stages), cy - small.height() / 2, pal.muted);
        }
        float room = (float) titleRoom(report, summary.stages, w);
        String heading = folded && !notice.isEmpty() ? notice : report.task();
        title.draw(title.trim(heading, room), x + tag + 17, cy - title.height() / 2, pal.ink);
        RtsIcons.draw(folded ? RtsIcons.Icon.EXPAND : RtsIcons.Icon.COLLAPSE,
                x + w - 17, cy, 14, pal.muted);
        if (folded) return;
        cy = y + HEADER + 8;
        for (var line : pages.get(page)) {
            int color = switch (line.field()) {
                case REASON -> report.alert() ? accent : pal.ink;
                case CHECK -> pal.trmAccentText();
                default -> pal.ink;
            };
            small.draw(line.field().label(report.state()), x + 14, cy - small.height() / 2, pal.muted);
            body.draw(body.trim(line.text(), (float) (w - 71)), x + 55, cy - body.height() / 2, color);
            cy += 17;
        }
        if (!notice.isEmpty()) {
            int noticeColor = switch (noticeTone) {
                case "warn" -> pal.trmWarn();
                case "err" -> pal.trmDanger();
                case "ok" -> pal.trmOk();
                default -> pal.trmAccentText();
            };
            body.draw(body.trim(notice, (float) (w - 28)), x + 14, cy - body.height() / 2, noticeColor);
        }
        String next = pages.size() > 1 ? (page + 1) + "/" + pages.size() + zhEn("  翻页", "  More")
                : zhEn("右键收起", "Right-click to fold");
        float actionWidth = (float) (w - small.width(next) - 36);
        double ty = y + h - 15 - small.height() / 2;
        small.draw(small.trim(details.action(), actionWidth), x + 14, ty, pal.muted);
        small.draw(next, x + w - 14 - small.width(next), ty, pal.trmAccentText());
        if (!summary.stages.isBlank()) {
            double bar = w - 32;
            drawRoundedRect(x + 16, y + h - 4, bar, 2.5, 1, pal.trmLine());
            drawRoundedRect(x + 16, y + h - 4, bar * summary.progress, 2.5, 1, accent);
        }
    }

    boolean click(int x, int y, int button) {
        if (!visible || x < left || x >= left + width || y < top || y >= top + height) return false;
        if (!compact && (minimized || button == 1 || (x >= left + width - 34 && y < top + 32))) {
            minimized = !minimized;
            return true;
        }
        if (!compact && pages.size() > 1 && y >= top + HEADER) {
            page = (page + 1) % pages.size();
            return true;
        }
        return false;
    }
}
