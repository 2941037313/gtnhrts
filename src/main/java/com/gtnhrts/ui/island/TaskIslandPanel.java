package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.LiquidGlassRenderer.LedState;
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
    private boolean production, keys;
    private List<List<TaskPanelText.Line>> pages = List.of();
    private int page, maxLines;
    private double lastWidth;
    static final int MIN_HEIGHT = 74; // header + one line + footer
    private static final int HEADER = 31;
    private boolean minimized, compact, visible, preferCompact;
    private TaskHudDetails details = TaskHudDetails.EMPTY;
    private String stages = "";
    private String notice = "";
    private String noticeTone = "info";
    private double left, top, width, height, panelHeight;
    private final TaskInventory inventory = new TaskInventory();
    private final ProductionFlow flow = new ProductionFlow();
    private String chatKey = "T";
    private static final int PAGE_WIDTH = 84;

    void reset() {
        visible = false;
        inventory.reset();
        flow.reset();
        minimized = false;
        report = null;
        production = false;
        details = TaskHudDetails.EMPTY;
        pages = List.of();
        page = 0;
    }

    void moveTo(double x, double y) {
        left = x;
        top = y;
    }

    boolean contains(int x, int y) {
        return visible && x >= left && x < left + width && y >= top && y < top + height;
    }

    void hide() { visible = false; }
    int pageIndex() { return page; }

    // Esc only changes the presentation. Keep the live card, page and inventory state intact.
    static int hintHeight(TaskReport task) {
        return task.advice().isBlank() || task.advice().equals(task.subtitle()) ? 44 : 61;
    }

    static void drawHint(TaskReport task, double x, double y, double w, double h) {
        var p = CommanderSkin.palette();
        int ink = task.stopped() ? p.trmDanger() : task.alert() ? p.trmWarn() : p.trmAccentText();
        var title = RtsTrueTypeFont.bold(12);
        var body = RtsTrueTypeFont.regular(11);
        float room = (float) w - 20;
        drawRoundedRect(x, y, w, h, 7, p.plate());
        title.draw(title.trimLabel(task.heading(), room), x + 10, y + 5, ink);
        body.draw(body.trimLabel(task.subtitle(), room), x + 10, y + 21, p.ink);
        if (h >= 61) body.draw(body.trimLabel(task.advice(), room), x + 10, y + 38, p.muted);
    }

    double prepare(MuoniumIslandBridge.RtsSummarySnapshot summary, TaskHudDetails currentDetails,
                   IslandLayout.Slot slot, String message, String tone) {
        return prepare(summary, currentDetails, slot, message, tone, summary.production != null, "T");
    }

    double prepare(MuoniumIslandBridge.RtsSummarySnapshot summary, TaskHudDetails currentDetails,
                   IslandLayout.Slot slot, String message, String tone, boolean showInventory, String chatKey) {
        this.chatKey = chatKey;
        TaskReport current = summary.report;
        double w = slot.width(), available = slot.availableHeight();
        if (summary.production != null) {
            if (!production) reset();
            production = true;
            report = current;
            left = slot.x();
            top = slot.y();
            width = w;
            visible = true;
            var card = summary.production;
            compact = com.gtnhrts.RtsConfig.uiIslandStyle == RtsDynamicIsland.STYLE_COMPACT
                    || available < card.textHeight(false, w) + (showInventory ? TaskInventory.MIN_HEIGHT : 0);
            int preferred = card.textHeight(compact, w);
            int minimum = card.hud().work() == null ? 38 : ProductionCard.MIN_PROCESS;
            keys = showInventory && available >= minimum + TaskInventory.SMALL_HEIGHT + TaskInventory.KEYS;
            double room = available - (keys ? TaskInventory.KEYS : 0);
            if (showInventory && available >= minimum + TaskInventory.SMALL_HEIGHT)
                room -= TaskInventory.SMALL_HEIGHT;
            panelHeight = Math.min(room, preferred);
            height = panelHeight;
            if (showInventory) height += inventory.fitProduction(w, available - panelHeight - (keys ? TaskInventory.KEYS : 0));
            if (height > panelHeight && keys) height += TaskInventory.KEYS;
            if (height == panelHeight) inventory.reset();
            return height;
        }
        if (production) reset();
        var font = RtsTrueTypeFont.regular(11.5f);
        boolean prefer = com.gtnhrts.RtsConfig.uiIslandStyle == RtsDynamicIsland.STYLE_COMPACT;
        if (preferCompact != prefer || report == null || !current.task().equals(report.task()) || current.state() != report.state()) {
            preferCompact = prefer;
            minimized = prefer;
            page = 0;
        }
        compact = available < MIN_HEIGHT;
        if (currentDetails.inspection() != null) {
            if (details.inspection() == null || !currentDetails.inspection().location().equals(details.inspection().location()))
                minimized = prefer;
            details = currentDetails;
            report = current;
            page = 0;
            pages = List.of();
            maxLines = 0;
            left = slot.x();
            top = slot.y();
            width = w;
            inventory.reset();
            height = panelHeight = compact || minimized ? 38 : MIN_HEIGHT;
            visible = true;
            return height;
        }
        notice = message.equals(current.reason()) || message.equals(current.step()) ? "" : message;
        noticeTone = tone;
        if (available < MIN_HEIGHT + 17 && !compact && !minimized) notice = "";
        int noticeHeight = notice.isEmpty() ? 0 : 17;
        int limit = Math.max(1, Math.min(current.reason().isBlank() ? 1 : 2, (int) ((available - HEADER - 26 - noticeHeight) / 17)));
        if (!current.equals(report) || !currentDetails.equals(details) || lastWidth != w || limit != maxLines
                || !summary.stages.equals(stages)) {
            var extra = new ArrayList<>(currentDetails.lines());
            String progress = progressLabel(summary);
            double room = titleRoom(current, progress, w);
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
        int lines = pages.size() > 1 ? limit : pages.get(page).size();
        panelHeight = minimized || compact ? 38 : HEADER + 17 * lines + noticeHeight + 26;
        height = panelHeight;
        if (showInventory && !minimized && !compact) height += inventory.fit(w, available - panelHeight);
        else inventory.reset();
        visible = true;
        return height;
    }

    static RtsIcons.Icon statusIcon(TaskReport report) {
        return switch (report.state()) {
            case WORKING -> RtsIcons.Icon.TASK;
            case PAUSED -> RtsIcons.Icon.PAUSE;
            case RETRYING -> RtsIcons.Icon.REFRESH;
            case WAITING -> RtsIcons.Icon.CLOCK;
            case HELD, FAILED -> RtsIcons.Icon.WARNING;
        };
    }

    static LedState ledState(TaskReport report) {
        if (report == null) return LedState.READY;
        return switch (report.state()) {
            case WORKING -> LedState.RUNNING;
            case PAUSED, WAITING, RETRYING -> LedState.RESTRICTED;
            case HELD, FAILED -> LedState.FAULT;
        };
    }

    static String progressLabel(MuoniumIslandBridge.RtsSummarySnapshot summary) {
        if (!Double.isFinite(summary.progress) || summary.stages.endsWith("/0")
                || summary.stages.isBlank() && summary.progress <= 0) return "";
        return Math.round(summary.progress * 100) + "%";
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
        double x = left, y = top, w = width, h = panelHeight;
        var pal = CommanderSkin.palette();
        boolean folded = minimized || compact;
        boolean inspection = details.inspection() != null;
        int accent = report.stopped() ? pal.trmDanger() : report.alert() ? pal.trmWarn() : pal.trmOk();
        boolean alert = report.alert() || report.stopped() || inspection;
        boolean glass = com.gtnhrts.RtsConfig.uiIslandStyle == RtsDynamicIsland.STYLE_LIQUID_GLASS;
        if (summary.production != null) {
            CommanderSkin.island(pal, x, y, w, height, 0, accent, report.stopped(), glass);
            summary.production.draw(pal, x, y, w, h, flow, System.currentTimeMillis());
            if (height > h) {
                inventory.draw(pal, x, y + h, w);
                if (keys) {
                    var font = RtsTrueTypeFont.regular(10);
                    String key = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
                    boolean paused = report.state() == TaskReport.State.PAUSED || report.state() == TaskReport.State.HELD;
                    String text = "[" + key + "] " + (paused ? zhEn("继续", "Resume") : zhEn("暂停", "Pause"))
                            + "    [Shift+" + key + "] " + zhEn("终止", "Stop");
                    font.drawCentered(font.trim(text, (float) w - 8), x + w / 2, y + height - TaskInventory.KEYS, pal.muted);
                }
            }
            return;
        }
        CommanderSkin.island(pal, x, y, w, height, folded ? 0 : inspection ? 24 : HEADER,
                inspection ? pal.trmWarn() : accent, alert, glass);
        if (inspection) {
            drawInspection(pal, folded);
            return;
        }
        var title = RtsTrueTypeFont.bold(12.5f);
        var body = RtsTrueTypeFont.regular(11.5f);
        var small = RtsTrueTypeFont.bold(10.5f);
        double cy = y + (folded ? 19 : 16);
        double tag = tagWidth(report, w);
        CommanderSkin.badge(pal, x + 8, cy - 10, tag, 20, RtsTheme.withAlpha(accent, .14f));
        CommanderSkin.led(pal, x + 15, cy - 3, 6, ledState(report));
        if (tag > 20) small.draw(report.state().label(), x + 28, cy - small.height() / 2, accent);
        String progress = progressLabel(summary);
        if (!progress.isEmpty()) {
            small.draw(progress, x + w - 33 - small.width(progress), cy - small.height() / 2, pal.ink);
        }
        float room = (float) titleRoom(report, progress, w);
        String heading = report.task();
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

        double ty = y + h - 12 - small.height() / 2;
        double actionEnd = x + w - 12;
        if (pages.size() > 1) {
            double start = x + w - PAGE_WIDTH;
            double middle = y + h - 12;
            String label = (page + 1) + "/" + pages.size();
            for (int i = 0; i < 2; i++) {
                double cx = start + (i == 0 ? 9 : 66);
                CommanderSkin.tile(pal, cx - 9, middle - 9, 18, 18, false, false);
                RtsIcons.draw(i == 0 ? RtsIcons.Icon.CHEVRON_LEFT : RtsIcons.Icon.CHEVRON_RIGHT,
                        cx, middle, 13, pal.trmAccentText());
            }
            small.drawCentered(label, start + 37.5, ty, pal.trmAccentText());
            String help = zhEn("按 " + chatKey + " 后点箭头", "Press " + chatKey + ", click arrows");
            if (w < 330) help = "[" + chatKey + "] " + zhEn("翻页", "Pages");
            if (start - x - 25 < small.width(help) + small.width(details.action())) help = "";
            actionEnd = start - small.width(help) - 7;
            small.draw(help, actionEnd, ty, pal.muted);
        }
        small.draw(small.trim(details.action(), (float) Math.max(0, actionEnd - x - 18)), x + 12, ty, pal.muted);
        if (height > panelHeight) inventory.draw(pal, left, top + panelHeight, width);
        if (!progress.isEmpty()) {
            CommanderSkin.progressBar(pal, x + 10, y + h - 25, w - 20, 4, summary.progress, accent,
                    report.state() == TaskReport.State.WORKING);
        } else {
            CommanderSkin.divider(pal, x + 10, y + h - 24, w - 20, true);
        }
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

        String skip = zhEn("本次跳过", "Skip once"), exclude = zhEn("拉黑", "Blacklist");
        double gap = width < 240 ? 8 : 18;
        if (CommanderSkin.shortcutWidth(keys, box.skip(), skip)
                + CommanderSkin.shortcutWidth(keys, box.exclude(), exclude) + gap > room) {
            skip = zhEn("跳过", "Skip");
        }
        double first = Math.min(CommanderSkin.shortcutWidth(keys, box.skip(), skip), (room - gap) / 2);
        CommanderSkin.shortcut(p, keys, box.skip(), skip, x, y + 50, first, p.trmAccentText());
        CommanderSkin.shortcut(p, keys, box.exclude(), exclude, x + first + gap, y + 50, room - first - gap, p.trmDanger());
    }

    boolean click(int x, int y, int button) {
        if (production) return false;
        if (!contains(x, y)) return false;
        if (!compact && (minimized || button == 1 || (x >= left + width - 34 && y < top + 32))) {
            minimized = !minimized;
            return true;
        }
        if (!compact && y >= top + panelHeight) return true; // read-only inventory
        if (!compact && button == 0 && pages.size() > 1 && y >= top + HEADER) {
            boolean previous = y >= top + panelHeight - 23 && x >= left + width - PAGE_WIDTH - 2
                    && x < left + width - PAGE_WIDTH + 21;
            page = Math.floorMod(page + (previous ? -1 : 1), pages.size());
            return true;
        }
        return false;
    }
}
