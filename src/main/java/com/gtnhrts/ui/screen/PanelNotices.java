package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.ArrayList;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Local feedback. Failures stay until dismissed and never get re-posted to the world HUD. */
final class PanelNotices {
    record Notice(String text, boolean failure, long expires) {}
    private record Painted(Notice notice, CommanderBounds area) {}
    private final List<Notice> pending = new ArrayList<>();
    private final List<Painted> shown = new ArrayList<>(2);

    void add(String message, boolean failure, long now) {
        if (message == null || message.isBlank()) return;
        String text = message.trim();
        expire(now);
        for (var old : pending) {
            if (old.text.equals(text) && old.failure && !failure) return;
        }
        pending.removeIf(n -> n.text.equals(text));
        pending.add(0, new Notice(text, failure, failure ? Long.MAX_VALUE : now + 3000));
        // A long burst of normal messages can never displace an outstanding failure.
        int slots = 2;
        for (var it = pending.iterator(); it.hasNext();) {
            var n = it.next();
            if (!n.failure && --slots < 0) it.remove();
        }
    }

    private void expire(long now) { pending.removeIf(n -> now >= n.expires); }

    List<Notice> visible(long now) {
        expire(now);
        return pending.subList(0, Math.min(2, pending.size()));
    }

    // Reserve the footer for Start, Pause, Resume and Stop, including on narrow windows.
    static CommanderBounds bounds(CommanderBounds window, int width, int index) {
        int bottom = window.bottom() - 64 - index * 36;
        return new CommanderBounds(window.cx() - width / 2, bottom - 32, width, 32);
    }

    static CommanderBounds inArea(CommanderBounds area, int width, int index, int count) {
        int top = area.cy() - 16 + (count - 1) * 18 - index * 36;
        return new CommanderBounds(area.cx() - width / 2, top, width, 32);
    }

    boolean active() {
        if (!pending.isEmpty()) expire(System.currentTimeMillis());
        return !pending.isEmpty();
    }

    void draw(LiquidWidgets ui, CommanderBounds window, CommanderBounds area, int mx, int my,
              RtsTheme.Palette colors, boolean covered) {
        shown.clear();
        if (covered || pending.isEmpty()) return;
        var font = RtsTrueTypeFont.bold(13);
        var cards = visible(System.currentTimeMillis());
        int max = area == null ? Math.max(112, window.w() - 28) : area.w();
        for (var n : cards) {
            String text = font.trim(n.text, max - 56);
            int width = Math.min(max, (int) Math.ceil(font.width(text)) + 56);
            var b = area == null ? bounds(window, width, shown.size())
                    : inArea(area, width, shown.size(), cards.size());
            var close = b.right(28);
            shown.add(new Painted(n, b));
            CommanderSkin.toastBox(colors, b.x(), b.y(), b.w(), b.h(),
                    n.failure ? colors.trmDanger() : colors.accent);
            RtsIcons.draw(n.failure ? RtsIcons.Icon.WARNING : RtsIcons.Icon.INFO,
                    b.x() + 16, b.cy(), 15, n.failure ? colors.trmDanger() : colors.accent);
            font.draw(text, b.x() + 27, b.cy() - font.height() / 2d, colors.ink);
            RtsIcons.draw(RtsIcons.Icon.CLOSE, close.cx(), close.cy(), 14,
                    close.contains(mx, my) ? colors.ink : colors.muted);
            if (b.contains(mx, my)) {
                if (close.contains(mx, my)) ui.deferTooltip(zhEn("关闭提示", "Dismiss"), mx, my);
                else if (!n.text.equals(text)) ui.deferTooltip(n.text, mx, my);
            }
        }
    }

    boolean click(int x, int y, int button) {
        for (var row : shown) {
            if (!row.area.contains(x, y)) continue;
            if (button == 0 && row.area.right(28).contains(x, y)) pending.remove(row.notice);
            return true;
        }
        return false;
    }
}
