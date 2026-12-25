package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;

/** Frozen z slots for overlay publishers; P104 LayerStack remains the only ordering source. */
public final class OverlayZOrder {
    public static final double HUD = 100.0d;
    public static final double MAP_REGION = 200.0d;
    public static final double MAP_PATH = 300.0d;
    public static final double MAP_MARKER = 400.0d;
    public static final double MAP_LABEL = 500.0d;
    public static final double ISLAND = 650.0d;
    public static final double NOTIFICATION = 700.0d;
    public static final double POPUP = 900.0d;
    public static final double SCREEN_MODAL = 1000.0d;
    private OverlayZOrder() { }
    public static double slot(OverlayKind kind) {
        if (kind == null) throw new IllegalArgumentException("kind required");
        return switch (kind) {
            case HUD -> HUD;
            case MAP_REGION -> MAP_REGION;
            case MAP_PATH -> MAP_PATH;
            case MAP_MARKER -> MAP_MARKER;
            case MAP_LABEL -> MAP_LABEL;
            case ISLAND -> ISLAND;
            case NOTIFICATION -> NOTIFICATION;
            case POPUP -> POPUP;
            case SCREEN_MODAL -> SCREEN_MODAL;
        };
    }
    /** A modal/popup below its frozen modal slot is a publisher alignment error, never repaired here. */
    public static boolean aligned(Overlay overlay) {
        if (overlay == null || !Double.isFinite(overlay.zOrder())) return false;
        if (overlay.kind() == OverlayKind.POPUP) return overlay.zOrder() >= POPUP;
        if (overlay.kind() == OverlayKind.SCREEN_MODAL) return overlay.zOrder() >= SCREEN_MODAL;
        return true;
    }
    public static boolean aboveNonModal(Overlay overlay) {
        return overlay != null && (overlay.kind() == OverlayKind.SCREEN_MODAL || overlay.kind() == OverlayKind.POPUP)
                && overlay.zOrder() > NOTIFICATION;
    }
}
