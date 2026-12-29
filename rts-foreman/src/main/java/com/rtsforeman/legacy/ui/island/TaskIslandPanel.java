package com.rtsforeman.legacy.ui.island;

import com.rtsforeman.legacy.client.RtsKeyHandler;
import com.rtsforeman.legacy.production.execution.TaskReport;
import com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer;
import com.rtsforeman.legacy.ui.glass.RtsIcons;
import com.rtsforeman.legacy.ui.glass.RtsTrueTypeFont;
import com.rtsforeman.legacy.ui.theme.RtsTheme;

import java.util.List;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;
import static com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer.drawRoundedRect;

/** Native task card or, with Muonium, a detail tray below its existing header. */
final class TaskIslandPanel {
    private TaskReport report;
    private List<List<TaskPanelText.Line>> pages = List.of();
    private int page, maxLines;
    private double lastWidth;
    private boolean shared, minimized, visible;
    private double left, top, width, height;

    void reset() {
        visible = false;
        minimized = false;
        report = null;
        page = 0;
    }

    void hide() { visible = false; }

    double prepare(TaskReport current, double w, double available, boolean docked) {
        var font = RtsTrueTypeFont.regular(11.5f);
        int limit = Math.max(1, Math.min(current.alert() ? 6 : 3, (int) ((available - 56) / 17)));
        if (report == null || !current.task().equals(report.task()) || current.state() != report.state()) {
            minimized = false;
            page = 0;
        }
        if (!current.equals(report) || lastWidth != w || limit != maxLines || shared != docked) {
            if (report != null && !report.step().equals(current.step())) page = 0;
            pages = TaskPanelText.pages(current, limit, w - 73, font::width);
            page = Math.min(page, pages.size() - 1);
            report = current;
            lastWidth = w;
            shared = docked;
            maxLines = limit;
        }
        if (minimized) return shared ? 22 : 38;
        return header() + 17 * pages.get(page).size() + (footer() ? 26 : 10);
    }

    private boolean footer() { return report.alert() || pages.size() > 1; }
    private int header() { return shared ? 7 : 31; }

    void draw(double x, double y, double w, double h, MuoniumIslandBridge.RtsSummarySnapshot summary) {
        left = x;
        top = y;
        width = w;
        height = h;
        visible = true;
        var pal = RtsTheme.resolvedPalette();
        int accent = report.stopped() ? pal.trmDanger() : report.alert() ? pal.trmWarn() : pal.trmOk();
        int bg = RtsTheme.withAlpha(pal.trmSurface(), .97f);
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, Math.min(14, h / 2), bg, bg,
                RtsTheme.withAlpha(accent, .53f), 1, .32f, 13, 3, 0, -1);
        var title = RtsTrueTypeFont.bold(12.5f);
        var body = RtsTrueTypeFont.regular(11.5f);
        var small = RtsTrueTypeFont.bold(10.5f);
        if (shared && minimized) {
            small.drawCentered(zhEn("展开任务详情", "Show task details"), x + w / 2, y + (h - small.height()) / 2, accent);
            return;
        }
        if (!shared) {
            double cy = y + (minimized ? 19 : 16);
            String label = report.state().label();
            double tag = small.width(label) + 16;
            drawRoundedRect(x + 10, cy - 10, tag, 20, 6, RtsTheme.withAlpha(accent, .14f));
            small.drawCentered(label, x + 10 + tag / 2, cy - small.height() / 2, accent);
            double right = x + w - 34;
            if (!summary.stages.isEmpty() && w > 220) {
                String completed = zhEn("已完成 ", "Done ") + summary.stages;
                right -= small.width(completed);
                small.draw(completed, right, cy - small.height() / 2, pal.muted);
            }
            float room = (float) Math.max(1, right - x - tag - 25);
            title.draw(title.trim(minimized ? report.subtitle() : report.task(), room),
                    x + tag + 17, cy - title.height() / 2, pal.ink);
            RtsIcons.draw(minimized ? RtsIcons.Icon.EXPAND : RtsIcons.Icon.COLLAPSE,
                    x + w - 17, cy, 14, pal.muted);
        }
        if (minimized) return;
        double cy = y + header() + 8;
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
        if (footer()) {
            String help = switch (report.state()) {
                case PAUSED -> "[" + RtsKeyHandler.stopAllKeyLabel() + "] " + zhEn("继续", "Resume");
                case HELD -> summary.stages.isEmpty()
                        ? "[" + RtsKeyHandler.openRtsKeyLabel() + "] " + zhEn("处理后在队列中继续", "Review order, then resume")
                        : "[" + RtsKeyHandler.stopAllKeyLabel() + "] " + zhEn("处理后继续", "Fix and resume");
                case WAITING, RETRYING -> zhEn("仍在自动处理", "Still working automatically");
                default -> "[" + RtsKeyHandler.openRtsKeyLabel() + "] " + zhEn("控制台", "Console");
            };
            String next = pages.size() > 1 ? zhEn("点击翻页 ", "Click for more ") + (page + 1) + "/" + pages.size()
                    : zhEn("右键收起", "Right-click to fold");
            float room = (float) (w - small.width(next) - 36);
            double ty = y + h - 15 - small.height() / 2;
            if (room > 25) small.draw(small.trim(help, room), x + 14, ty, pal.muted);
            small.draw(next, x + w - 14 - small.width(next), ty, pal.trmAccentText());
        }
        if (!summary.stages.isBlank()) {
            double bar = w - 32;
            drawRoundedRect(x + 16, y + h - 4, bar, 2.5, 1, pal.trmLine());
            drawRoundedRect(x + 16, y + h - 4, bar * summary.progress, 2.5, 1, accent);
        }
    }

    boolean click(int x, int y, int button) {
        if (!visible || x < left || x >= left + width || y < top || y >= top + height) return false;
        if (minimized || button == 1 || (!shared && x >= left + width - 34 && y < top + 32)) {
            minimized = !minimized;
            return true;
        }
        if (pages.size() > 1 && (shared || y >= top + header())) {
            page = (page + 1) % pages.size();
            return true;
        }
        return shared;
    }
}
