package com.gtnhrts.ui.hud;

/** One claim per render tick, including frames where Angelica reuses its previous HUD texture. */
final class HudFrame {
    enum Source { FORGE, ANGELICA, GUI }

    private boolean claimed;

    void begin() {
        claimed = false;
    }

    boolean claim(Source source, boolean renderingCache) {
        if (claimed || (source == Source.FORGE && renderingCache)) return false;
        claimed = true;
        return true;
    }
}
