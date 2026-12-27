package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** A decision stays open until a button or Escape is pressed. Callers revalidate the target on acceptance. */
record ActionConfirmation(String title, String message, String action, boolean danger, Runnable accept) implements LiquidOverlays.Decision {
    public CommanderBounds bounds(int w, int h) {
        int width = Math.min(460, w - 16), height = Math.min(156, h - 16);
        return new CommanderBounds((w - width) / 2, (h - height) / 2, width, height);
    }

    public void build(CommanderWidgets k, Runnable cancel, Runnable proceed) {
        k.dialog(danger);
        var header = k.header.inset(k.pad, 0);
        k.title(header.before(32), title, danger ? Icon.WARNING : Icon.CHECK);
        k.icon(header.right(28), Icon.CLOSE, zhEn("返回", "Back"), cancel);
        var body = k.body;
        var content = body.above(36);
        var lines = RtsTrueTypeFont.regular(13).wrap(message, Math.max(1, content.w() - 14), Math.max(1, content.h() / 18));
        k.paint(content, (w,h,over) -> {
            int y = (h - lines.size() * 18) / 2;
            for (var line : lines) {
                text(line, 7, y, w - 14, 18, 13, k.colors.ink);
                y += 18;
            }
            if (over) k.tooltip(message);
        });
        var actions = body.bottom(30);
        int left = Math.min(actions.w() / 2 - 3, Math.max(80, actions.w() / 3));
        k.button(actions.left(left), zhEn("取消", "Cancel"), Style.OUTLINE, cancel);
        var primary = actions.after(left + 6);
        if (!danger) k.button(primary, action, Style.PRIMARY, proceed);
        else k.hit(primary, (w,h,over) -> {
            CommanderSkin.danger(k.colors, 0, 0, w, h, over, true);
            center(action, 0, 0, w, h, 13, k.colors.trmDanger());
            if (over) k.tooltip(action);
        }, mouse -> { if (mouse == 0) proceed.run(); });
    }
}
