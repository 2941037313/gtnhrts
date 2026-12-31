package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.MachineIoDraft;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.api.ui.UnifiedBindDraft.Mode;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Read-only view of the current pick. WorldBinding and Builder3DHud own all input and confirmation. */
final class BindingHud {
    private BindingHud() {}

    private static final int BAR = 32, BODY = 40, KEYS = 28, WARNING = 20;
    private static final int KEY_GAP = 12;
    private static final MachineIoDraft.Point[] POINTS = MachineIoDraft.Point.values();

    record Hint(String key, String action) {
        int width(RtsTrueTypeFont font) { return CommanderSkin.shortcutWidth(font, key, action); }
    }

    static List<Hint> shortcuts(boolean unified, boolean wheel, boolean confirm) {
        Hint pick = new Hint(zhEn("左键", "LMB"), zhEn("选择", "Pick"));
        Hint undo = new Hint(zhEn("右键", "RMB"), zhEn("撤销", "Undo"));
        Hint enter = new Hint("Enter", confirm ? zhEn("确认", "Confirm") : zhEn("保存", "Save"));
        Hint cancel = new Hint("Esc", zhEn("取消", "Cancel"));
        Hint cycle = new Hint(zhEn("滚轮", "Wheel"), unified ? zhEn("切换模式", "Mode") : zhEn("切换位置", "Point"));
        if (!unified) return wheel ? List.of(pick, undo, cycle, enter, cancel) : List.of(pick, undo, enter, cancel);
        Hint view = new Hint("Tab", zhEn("俯视", "Overhead"));
        return wheel ? List.of(pick, undo, cycle, view, enter, cancel) : List.of(pick, undo, view, enter, cancel);
    }

    static int rowWidth(List<Hint> hints, RtsTrueTypeFont font) {
        int width = KEY_GAP * (hints.size() - 1);
        for (Hint hint : hints) width += hint.width(font);
        return width;
    }

    static List<Hint> machinePickHints() {
        return List.of(new Hint(zhEn("左键", "LMB"), zhEn("打开设置", "Open settings")),
                new Hint("Tab", zhEn("俯视", "Overhead")), new Hint("Esc", zhEn("取消", "Cancel")));
    }

    static CommanderBounds bounds(int sw, int sh, int guiHeight, int desiredWidth, int keyRows, boolean warning) {
        int width = Math.min(desiredWidth, sw - 20);
        int height = BAR + BODY + KEYS + (warning ? WARNING : 0) + (keyRows - 1) * 19;
        int hotbar = Math.min(sh / 4, (int) Math.ceil(46.0 * sh / Math.max(1, guiHeight)));
        int bottom = sh - hotbar - 8;
        // Errors grow downwards without pushing the selected mode across the crosshair.
        int maxHeight = height + (warning ? 0 : WARNING);
        int top = Math.min(sh / 2 + Math.min(74, sh / 10), bottom - maxHeight);
        if (top < sh / 2 + 18) top = sh / 2 - 18 - maxHeight;
        return new CommanderBounds((sw - width) / 2, Math.max(6, top), width, height);
    }

    static void draw(UnifiedBindDraft draft, BindingSelection selection, String error, int guiHeight) {
        var p = CommanderSkin.palette();
        var modes = draft == null ? List.<Mode>of() : draft.availableModes();
        var io = draft != null ? null : selection.draft.machineIo;
        var hints = draft != null && draft.flightZone() ? List.of(
                new Hint(zhEn("左键", "LMB"), zhEn("点选", "Pick")),
                new Hint(zhEn("右键", "RMB"), zhEn("撤销", "Undo")),
                new Hint(zhEn("滚轮", "Wheel"), zhEn("高度", "Height")),
                new Hint("Tab", zhEn("俯视", "Overhead")),
                new Hint("Enter", zhEn("保存", "Save")), new Hint("Esc", zhEn("取消", "Cancel")))
                : draft != null && draft.openOnPick() ? machinePickHints()
                : shortcuts(draft != null, modes.size() > 1 || io != null, draft != null && draft.selecting());
        var font = RtsTrueTypeFont.bold(11);
        int keyWidth = rowWidth(hints, font);
        int desired = Math.max(keyWidth + 28, io != null ? 560 : 468);
        boolean wrap = keyWidth > UiScaleFrame.widthInt() - 40;
        boolean warning = error != null && !error.isBlank();
        var b = bounds(UiScaleFrame.widthInt(), UiScaleFrame.heightInt(), guiHeight, desired, wrap ? 2 : 1, warning);
        CommanderSkin.window(p, b.x(), b.y(), b.w(), b.h(), BAR);
        var bar = b.top(BAR).inset(8, 4);
        if (io != null) drawPorts(p, bar, io);
        else if (modes.size() > 1) drawModes(p, bar, modes, draft.mode());
        else if (draft != null) drawHeading(p, bar, icon(draft), title(draft), draft.mode().rgb);
        else drawHeading(p, bar, switch (selection.draft.kind) {
            case CROP_FARM -> Icon.SPECIAL_LEAF;
            case PRODUCTION_LINE -> Icon.LINES;
            default -> Icon.FIT;
        }, selection.draft.label, p.accent);

        int y = b.y() + BAR;
        var prompt = RtsTrueTypeFont.bold(12);
        var info = RtsTrueTypeFont.regular(11.5f);
        String instruction = draft == null ? selection.prompt() : hint(draft);
        if (draft != null ? draft.area.isReady() : selection.area.isReady()
                && selection.draft.kind != com.gtnhrts.api.ui.RegionDrawDraft.TargetKind.CROP_FARM)
            instruction = zhEn("中键输入高度 · 滚轮调顶 · Shift+滚轮调底", "MMB height · Wheel top · Shift+wheel base");
        if (io != null) {
            if (io.ready()) instruction = zhEn("核对三个位置", "Check all three positions");
            for (var point : POINTS) {
                var column = bar.cell(point.ordinal(), POINTS.length, 4);
                String pos = info.trim(BindingSelection.coords(io.pos(point)), column.w() - 6);
                info.drawCentered(pos, column.cx(), y + 10 - info.height() / 2, p.trmAccentText());
            }
        } else {
            String summary = draft == null ? selection.areaPositions() : summary(draft);
            info.drawCentered(info.trim(summary, b.w() - 20), b.cx(), y + 29 - info.height() / 2, p.trmAccentText());
        }
        int promptY = y + (io == null ? 11 : 29);
        prompt.drawCentered(prompt.trimLabel(instruction, b.w() - 20), b.cx(), promptY - prompt.height() / 2, p.ink);
        y += BODY;
        if (warning) {
            String text = font.trim(error, b.w() - 48);
            double left = b.cx() - (font.width(text) + 18) / 2;
            LiquidGlassRenderer.drawRoundedRect(b.x() + 8, y, b.w() - 16, 18, 3, p.trmDangerSoft());
            RtsIcons.draw(Icon.WARNING, left + 7, y + 9, 13, p.trmDanger());
            font.draw(text, left + 18, y + 9 - font.height() / 2, p.trmDanger());
            y += WARNING;
        }
        LiquidGlassRenderer.drawRoundedRect(b.x() + 9, y, b.w() - 18, 1, 0, p.border);
        if (wrap) {
            int split = hints.size() / 2;
            drawKeys(p, hints.subList(0, split), font, b.cx(), y + KEYS / 2);
            drawKeys(p, hints.subList(split, hints.size()), font, b.cx(), y + KEYS / 2 + 19);
        } else drawKeys(p, hints, font, b.cx(), y + KEYS / 2);
    }

    private static void drawKeys(Palette p, List<Hint> hints, RtsTrueTypeFont font, int cx, int cy) {
        int left = cx - rowWidth(hints, font) / 2;
        for (Hint hint : hints) {
            int width = hint.width(font);
            CommanderSkin.shortcut(p, font, hint.key(), hint.action(), left, cy, width, p.muted);
            left += width + KEY_GAP;
        }
    }

    static Icon icon(UnifiedBindDraft draft) {
        if (draft.flightZone()) return Icon.BAN;
        return switch (draft.mode()) {
            case REMOVE -> Icon.BAN;
            case RESTORE -> Icon.RESUME;
            case IO_INPUT -> Icon.DOWNLOAD;
            case IO_OUTPUT -> Icon.SEND;
            case IO_BUFFER -> Icon.LOCK;
            default -> switch (draft.context()) {
                case MACHINES -> Icon.CUBE_3D;
                case STORAGE -> Icon.STORAGE;
                case AREAS -> Icon.FIT;
                case MULTIBLOCK -> Icon.LINES;
            };
        };
    }

    static String title(UnifiedBindDraft draft) {
        return draft.selecting() && !draft.label.isBlank() ? draft.label : draft.mode().label();
    }

    static String hint(UnifiedBindDraft draft) {
        return draft.prompt();
    }

    static String summary(UnifiedBindDraft draft) {
        if (draft.context() == UnifiedBindDraft.Context.MULTIBLOCK && draft.mbPorts().isEmpty()) {
            return zhEn("已选控制器 ×", "Selected controllers ×") + draft.mbControllers().size();
        }
        if (draft.flightZone() && !draft.area.isReady() && WorldBinding.get().overheadDraft() == null) {
            return zhEn("底面跟随地面，顶面以上仍可飞行", "Only the highlighted volume blocks flight");
        }
        return draft.summaryLine();
    }

    private static void drawHeading(Palette p, CommanderBounds row, Icon icon, String label, int rgb) {
        var font = RtsTrueTypeFont.bold(12.5f);
        String text = font.trimLabel(label, row.w() - 30);
        double start = row.cx() - (font.width(text) + 27) / 2;
        badge(p, icon, rgb, start, row.cy());
        font.draw(text, start + 27, row.cy() - font.height() / 2, p.ink);
    }

    static void badge(Palette p, Icon icon, int rgb, double x, double cy) {
        int color = rgb | 0xFF000000;
        LiquidGlassRenderer.drawRoundedRect(x, cy - 10, 20, 20, 4, RtsTheme.withAlpha(color, .16f));
        RtsIcons.draw(icon, x + 10, cy, 14, p.dark ? color : RtsTheme.blendColor(color, p.ink, .43f));
    }

    private static void drawModes(Palette p, CommanderBounds bar, List<Mode> modes, Mode current) {
        var font = RtsTrueTypeFont.bold(11.5f);
        for (int i = 0; i < modes.size(); i++) {
            Mode mode = modes.get(i);
            var cell = bar.cell(i, modes.size(), 4);
            boolean selected = current == mode;
            if (selected) CommanderSkin.tile(p, cell.x(), cell.y(), cell.w(), cell.h(), false, true);
            String name = font.trim(mode.label(), cell.w() - 22);
            double start = cell.cx() - (font.width(name) + 12) / 2;
            LiquidGlassRenderer.drawRoundedRect(start, cell.cy() - 3, 6, 6, 2, mode.rgb | 0xFF000000);
            font.draw(name, start + 12, cell.cy() - font.height() / 2, selected ? p.trmAccentText() : p.muted);
        }
    }

    private static void drawPorts(Palette p, CommanderBounds bar, MachineIoDraft io) {
        var font = RtsTrueTypeFont.bold(11.5f);
        for (var point : POINTS) {
            var cell = bar.cell(point.ordinal(), POINTS.length, 4);
            boolean selected = point == io.next(), done = io.pos(point) != null;
            if (selected) CommanderSkin.tile(p, cell.x(), cell.y(), cell.w(), cell.h(), false, true);
            var icon = done ? Icon.CHECK : point == MachineIoDraft.Point.MACHINE ? Icon.CUBE_3D
                    : point == MachineIoDraft.Point.INPUT ? Icon.DOWNLOAD : Icon.SEND;
            int color = selected ? p.trmAccentText() : done ? p.trmOk() : p.muted;
            String label = point.label();
            double x = cell.cx() - (font.width(label) + 19) / 2;
            RtsIcons.draw(icon, x + 7, cell.cy(), 14, color);
            font.draw(label, x + 19, cell.cy() - font.height() / 2, color);
        }
    }
}
