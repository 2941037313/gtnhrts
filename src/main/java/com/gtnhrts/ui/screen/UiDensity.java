package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;

/** Logical dimensions, independent of the player's Minecraft GUI scale. */
enum UiDensity {
    COMFORTABLE(24, 30, 44, 44),
    STANDARD(22, 28, 36, 38),
    COMPACT(20, 26, 30, 32);

    // The settings selector saves its option index, so keep these IDs stable.
    private static final UiDensity[] BY_ID = values();
    static final UiDensity DEFAULT = BY_ID[RtsConfig.DEFAULT_UI_DENSITY];

    final int slot, station, line, order;

    UiDensity(int slot, int station, int line, int order) {
        this.slot = slot;
        this.station = station;
        this.line = line;
        this.order = order;
    }

    static UiDensity current() {
        int id = RtsConfig.uiDensity;
        return id >= 0 && id < BY_ID.length ? BY_ID[id] : DEFAULT;
    }

    static int slotPitch(int viewport, int guiWidth, boolean nei, UiDensity density) {
        if (!nei || density != STANDARD || guiWidth <= 0 || viewport <= 0) return density.slot;
        int target = Math.round(18f * viewport / guiWidth);
        return target < 21 ? COMPACT.slot : target > 23 ? COMFORTABLE.slot : STANDARD.slot;
    }
}
