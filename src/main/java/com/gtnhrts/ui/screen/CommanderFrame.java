package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;

/** The main window reserves the same three strips for rendering, input and NEI exclusions. */
record CommanderFrame(CommanderBounds header, CommanderBounds rail, CommanderBounds body, CommanderBounds footer) {
    static CommanderFrame fit(CommanderBounds window, boolean expanded) {
        var frame = window.local();
        int pad = window.pad();
        int bar = frame.h() < 340 ? 28 : frame.h() < 510 ? 36 : frame.h() < 650 ? 42 : 46;
        int rail = frame.w() >= 740 ? 54 : frame.w() >= 470 ? 44 : 34;
        if (expanded && frame.w() >= 540) rail = RtsI18n.isChinese() ? 96 : Math.min(118, frame.w() / 5);
        var center = frame.below(bar).above(bar);
        return new CommanderFrame(frame.top(bar), center.left(rail), center.after(rail).before(pad),
                frame.bottom(bar));
    }

    boolean expanded() { return rail.w() > 64; }

    CommanderBounds search() {
        int pad = header.pad();
        int room = header.w() - 2 * pad - 8 * pitch() - 2 * pad;
        int width = Math.min(room, Math.min(530, Math.max(184, header.w() * 47 / 100)));
        int left = Math.max(pad + 3 * pitch() + pad, (header.w() - width - 2 * pitch()) / 2);
        return new CommanderBounds(left, (header.h() - pitch()) / 2, width, pitch());
    }

    int pitch() {
        return Math.min(header.h() - 6, Math.min(36, (header.w() - 4 * header.pad() - 90) / 8));
    }

    CommanderBounds queueButton() {
        int pitch = pitch();
        return footer.inset(header.pad(), (footer.h() - pitch) / 2).top(pitch).right(pitch + 23);
    }
}
