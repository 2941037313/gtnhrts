package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.glass.CommanderSkin;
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
        if (currentDetails.inspection() != null) {
            if (details.inspection() == null || !currentDetails.inspection().location().equals(details.inspection().location()))
                minimized = false;
            details = currentDetails;
            report = current;
            page = 0;
            pages = List.of();
            maxLines = 0;
            left = slot.x();
            top = slot.y();
            width = w;
            height = compact || minimized ? 38 : MIN_HEIGHT;
            visible = true;
            return height;
        }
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

    static RtsIcons.Icon statusIcon(TaskReport report) {
        return switch (report.state()) {
            case WORKING -> RtsIcons.Icon.PLAY;
            case PAUSED -> RtsIcons.Icon.PAUSE;
            case RETRYING -> RtsIcons.Icon.REFRESH;
            case WAITING -> RtsIcons.Icon.CLOCK;
            case HELD, FAILED -> RtsIcons.Icon.WARNING;
        };
    }

    private static double tagWidth(TaskReport report, double w) {
        double label = RtsTrueTypeFont.bold(10.5f).width(report.state().label());
        return w < 185 || label + 26 > w * .42 ? 20 : label + 26;
    }

    private static double stageWidth(String stages, double w) {
        return stages.isEmpty() ? 0 : Math.min(w * .24, RtsTrueTypeFont.bold(10.5f).width(stages)) + 7;
    }

    private static double titleRoom(TaskReport report, String stages, double w) {
        return Math.max(1, w - 48 - tagWidth(report, w) - stageWidth(stages, w));
    }

    private void foldButton(RtsTheme.Palette p, boolean folded, double cy) {
        if (compact) return;
        CommanderSkin.tile(p, left + width - 27, cy - 10, 20, 20, false, false);
        RtsIcons.draw(folded ? RtsIcons.Icon.EXPAND : RtsIcons.Icon.COLLAPSE, left + width - 17, cy, 13, p.ink);
    }

    void draw(MuoniumIslandBridge.RtsSummarySnapshot summary) {
        double x = left, y = top, w = width, h = height;
        var pal = CommanderSkin.palette();
        boolean folded = minimized || compact;
        boolean inspection = details.inspection() != null;
        CommanderSkin.window(pal, x, y, w, h, folded ? 0 : inspection ? 24 : HEADER);
        if (inspection) {
            drawInspection(pal, folded);
            return;
        }
        var title = RtsTrueTypeFont.bold(12.5f);
        var body = RtsTrueTypeFont.regular(11.5f);
        var small = RtsTrueTypeFont.bold(10.5f);
        int accent = report.stopped() ? pal.trmDanger() : report.alert() ? pal.trmWarn() : pal.trmOk();
        double cy = y + (folded ? 19 : 16);
        double tag = tagWidth(report, w);
        drawRoundedRect(x + 8, cy - 10, tag, 20, 4, RtsTheme.withAlpha(accent, .14f));
        RtsIcons.draw(statusIcon(report), x + 18, cy, 12, accent);
        if (tag > 20) small.draw(report.state().label(), x + 28, cy - small.height() / 2, accent);
        if (!summary.stages.isEmpty()) {
            String stage = small.trim(summary.stages, (float) (stageWidth(summary.stages, w) - 7));
            small.draw(stage, x + w - 33 - small.width(stage), cy - small.height() / 2, pal.muted);
        }
        float room = (float) titleRoom(report, summary.stages, w);
        String heading = folded && !notice.isEmpty() ? notice : report.task();
        title.draw(title.trimLabel(heading, room), x + tag + 15, cy - title.height() / 2, pal.ink);
        foldButton(pal, folded, cy);
        if (folded) return;
        cy = y + HEADER + 9;
        for (var line : pages.get(page)) {
            int color = switch (line.field()) {
                case REASON -> report.alert() ? accent : pal.ink;
                case CHECK -> pal.trmAccentText();
                default -> pal.ink;
            };
            small.draw(line.field().label(report.state()), x + 12, cy - small.height() / 2, pal.muted);
            body.draw(body.trim(line.text(), (float) (w - 68)), x + 55, cy - body.height() / 2, color);
            cy += 17;
        }
        if (!notice.isEmpty())
            body.draw(body.trim(notice, (float) (w - 24)), x + 12, cy - body.height() / 2,
                    RtsDynamicIsland.toneColor(noticeTone, pal));

        String next = pages.size() > 1 ? (page + 1) + "/" + pages.size() + zhEn("  翻页", "  More") : "";
        float actionWidth = (float) (w - small.width(next) - 32);
        double ty = y + h - 13 - small.height() / 2;
        small.draw(small.trim(details.action(), actionWidth), x + 12, ty, pal.muted);
        small.draw(next, x + w - 12 - small.width(next), ty, pal.trmAccentText());
        drawRoundedRect(x + 10, y + h - 24, w - 20, 1, 0, pal.border);
        if (!summary.stages.isBlank())
            drawRoundedRect(x + 10, y + h - 24, (w - 20) * summary.progress, 2, 1, accent);
    }

    /** Four lines inside the existing obstacle-aware slot, with a reserved column for coordinates. */
    private void drawInspection(RtsTheme.Palette p, boolean folded) {
        var box = details.inspection();
        var heading = RtsTrueTypeFont.bold(12);
        var body = RtsTrueTypeFont.regular(11.5f);
        var keys = RtsTrueTypeFont.bold(10.5f);
        double x = left + 10, y = top + (folded ? 19 : 12);
        float room = (float) width - 20;
        float titleRoom = room - (compact ? 0 : 22);
        float position = Math.min(titleRoom, heading.width(box.location()));
        float icon = titleRoom - position > 42 ? 18 : 0;
        if (icon > 0) RtsIcons.draw(RtsIcons.Icon.WARNING, x + 7, y, 14, p.trmWarn());
        heading.draw(heading.trimLabel(box.name(), titleRoom - position - icon - 6), x + icon, y - heading.height() / 2, p.ink);
        heading.draw(heading.trim(box.location(), position), x + titleRoom - position, y - heading.height() / 2, p.ink);
        foldButton(p, folded, y);
        if (folded) return;
        String reason = report.task() + (report.detail().isEmpty() ? "" : " · " + report.detail());
        body.draw(body.trim(reason, room), x, y + 20 - body.height() / 2, p.trmWarn());
        String open = zhEn("走近并打开高亮的容器", "Walk up and open the highlighted container");
        if (body.width(open) > room) open = zhEn("走近后手动打开", "Move closer and open it");
        body.draw(body.trim(open, room), x, y + 35 - body.height() / 2, p.ink);

        String skip = zhEn("本次跳过", "Skip once"), exclude = zhEn("移出工作区", "Remove from workspace");
        double gap = width < 240 ? 8 : 18;
        if (CommanderSkin.shortcutWidth(keys, box.skip(), skip)
                + CommanderSkin.shortcutWidth(keys, box.exclude(), exclude) + gap > room) {
            skip = zhEn("跳过", "Skip");
            exclude = zhEn("移出", "Remove");
        }
        double first = Math.min(CommanderSkin.shortcutWidth(keys, box.skip(), skip), (room - gap) / 2);
        CommanderSkin.shortcut(p, keys, box.skip(), skip, x, y + 50, first, p.trmAccentText());
        CommanderSkin.shortcut(p, keys, box.exclude(), exclude, x + first + gap, y + 50, room - first - gap, p.trmDanger());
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
