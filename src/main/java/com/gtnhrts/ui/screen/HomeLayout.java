package com.gtnhrts.ui.screen;

/** The home page shares one card on narrow screens and hides the shortcut row before either card gets clipped. */
record HomeLayout(boolean tabbed, CommanderBounds tabs, CommanderBounds recovery, CommanderBounds queue,
                  CommanderBounds machines, CommanderBounds shortcuts) {
    static HomeLayout fit(CommanderBounds body, int gap, boolean interrupted) {
        boolean tabbed = body.w() < 588 || body.h() < 325;
        var tabs = body.top(tabbed ? 30 : 0);
        if (tabbed) body = body.below(34);
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        int shelf = body.h() < 290 ? 0 : Math.max(90, Math.min(166, body.h() * 30 / 100));
        var cards = body.above(shelf == 0 ? 0 : shelf + gap);
        var left = tabbed ? cards : cards.left((cards.w() - gap) / 2);
        var right = tabbed ? cards : cards.after(left.w() + gap);
        return new HomeLayout(tabbed, tabs, recovery, left, right, body.bottom(shelf));
    }

    int shortcutCount(int recipes) {
        return shortcuts.h() == 0 ? 0 : Math.min(recipes, Math.max(1, Math.min(6, shortcuts.w() / 116)));
    }
}
