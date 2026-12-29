package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.function.IntConsumer;

import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Toolbar buttons have a single hit area, including the whitespace around each glyph. */
final class CommanderBars {
    enum Tone { PLAIN, SELECTED, START, STOP }

    private CommanderBars() {}

    static void button(CommanderWidgets k, CommanderBounds box, Icon icon, String tip, Tone tone, Runnable click) {
        control(k, box, icon, tip, tone, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
    }

    static void control(CommanderWidgets k, CommanderBounds box, Icon icon, String tip, Tone tone, IntConsumer click) {
        var p = k.colors;
        k.hit(box, (w, h, over) -> {
            int ink = switch (tone) {
                case START -> p.onAccent();
                case STOP -> p.trmDanger();
                case SELECTED -> p.trmAccentText();
                default -> over ? p.ink : p.muted;
            };
            int fill = switch (tone) {
                case START -> over ? p.accentHover : p.accent;
                case STOP -> over ? RtsTheme.blendColor(p.trmDangerSoft(), p.trmDanger(), .12f) : p.trmDangerSoft();
                case SELECTED -> p.accentSoft();
                default -> over ? p.hover : 0;
            };
            if (click == null) {
                ink = RtsTheme.withAlpha(p.muted, .42f);
                fill = 0;
            }
            if (fill != 0) rect(2, 1, w - 4, h - 2, Math.min(9, h / 4), fill);
            RtsIcons.draw(icon, w * .5, h * .5, Math.min(20, Math.min(w, h) - 6), ink);
            if (over) k.tooltip(tip);
        }, click);
    }

    static void divider(CommanderWidgets k, CommanderBounds box) {
        k.paint(box, (w,h,over) -> rect(w / 2, h / 4, 1, h / 2, 0, k.colors.trmHairline()));
    }

    static void status(CommanderWidgets k, CommanderBounds box, String state, String detail, int color, String tip,
                       IntConsumer click) {
        k.hit(box, (w,h,over) -> {
            if (over) rect(0, 1, w, h - 2, 6, k.colors.hover);
            rect(9, h / 2 - 3, 7, 7, 4, color);
            int caption = Math.min(w - 24, (int) Math.ceil(com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(13).width(state)));
            strong(state, 23, 0, caption + 1, h, 13, k.colors.ink);
            if (w > caption + 96 && !detail.isEmpty())
                text(detail, caption + 36, 0, w - caption - 40, h, 12, k.colors.muted);
            if (over) k.tooltip(tip);
        }, click);
    }

    static void queueAdd(CommanderWidgets k, CommanderBounds box, String tip, Runnable click) {
        var p = k.colors;
        k.hit(box, (w,h,over) -> {
            int ink = click == null ? p.muted : over ? p.accent : p.ink;
            if (over && click != null) rect(0, 1, w, h - 2, 6, p.hover);
            RtsIcons.draw(Icon.LIST, w / 2d - 3, h / 2d - 1, 15, ink);
            RtsIcons.draw(Icon.PLUS, w / 2d + 6, h / 2d + 4, 10, ink);
            if (over) k.tooltip(tip);
        }, click == null ? null : button -> { if (button == 0) click.run(); });
    }
}
