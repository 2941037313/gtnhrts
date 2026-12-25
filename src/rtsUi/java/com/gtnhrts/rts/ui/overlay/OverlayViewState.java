package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Instance-local overlay UI state only. P104 has no arbitrary named overlay state slice and
 * P113 is forbidden to invent persistence keys/PageIds, so this state is intentionally not
 * written to any repository; cross-session persistence is NEED_SHARED_CHANGE(P026/P104/P113).
 */
public final class OverlayViewState {
    private boolean hudEnabled = true;
    private boolean islandExpanded, muted, regionVisible = true, pathVisible = true, markerVisible = true,
            labelVisible = true, oreVisible = true, containerVisible = true;
    private String selectedMarker = "";
    private final Set<String> collapsed = new LinkedHashSet<>();
    private OverlayViewState() { }
    /** New independent state; no static/singleton/thread-local and no persisted slice claims. */
    public static OverlayViewState memory() { return new OverlayViewState(); }
    public boolean hudEnabled() { return hudEnabled; }
    public void setHudEnabled(boolean value) { hudEnabled = value; }
    public boolean islandExpanded() { return islandExpanded; }
    public void setIslandExpanded(boolean value) { islandExpanded = value; }
    public boolean toggleIslandExpanded() { islandExpanded = !islandExpanded; return islandExpanded; }
    public boolean muted() { return muted; }
    public void setMuted(boolean value) { muted = value; }
    public boolean regionVisible() { return regionVisible; }
    public boolean pathVisible() { return pathVisible; }
    public boolean markerVisible() { return markerVisible; }
    public boolean labelVisible() { return labelVisible; }
    public boolean oreVisible() { return oreVisible; }
    public boolean containerVisible() { return containerVisible; }
    public void setRegionVisible(boolean value) { regionVisible = value; }
    public void setPathVisible(boolean value) { pathVisible = value; }
    public void setMarkerVisible(boolean value) { markerVisible = value; }
    public void setLabelVisible(boolean value) { labelVisible = value; }
    public void setOreVisible(boolean value) { oreVisible = value; }
    public void setContainerVisible(boolean value) { containerVisible = value; }
    public boolean layerVisible(OverlayKind kind) {
        if (kind == null) return false;
        return switch (kind) {
            case HUD -> hudEnabled; case MAP_REGION -> regionVisible; case MAP_PATH -> pathVisible;
            case MAP_MARKER -> markerVisible; case MAP_LABEL -> labelVisible;
            case ISLAND, NOTIFICATION, POPUP, SCREEN_MODAL -> true;
        };
    }
    public void setLayerVisible(OverlayKind kind, boolean visible) {
        if (kind == null) throw new IllegalArgumentException("kind required");
        switch (kind) {
            case HUD -> setHudEnabled(visible); case MAP_REGION -> setRegionVisible(visible);
            case MAP_PATH -> setPathVisible(visible); case MAP_MARKER -> setMarkerVisible(visible);
            case MAP_LABEL -> setLabelVisible(visible);
            default -> throw new IllegalArgumentException("layer toggle not local to overlay: " + kind);
        }
    }
    public boolean visible(Overlay overlay) {
        Object kind = overlay == null ? null : overlay.data().get("markerKind");
        String markerKind = kind instanceof String s ? s : "";
        return overlay != null && layerVisible(overlay.kind()) && (overlay.kind() != OverlayKind.MAP_MARKER
                || !"ORE".equalsIgnoreCase(markerKind) || oreVisible)
                && (overlay.kind() != OverlayKind.MAP_MARKER
                || !"CONTAINER".equalsIgnoreCase(markerKind) || containerVisible);
    }
    public String selectedMarker() { return selectedMarker; }
    public void selectMarker(String id) { selectedMarker = id == null ? "" : id; }
    public boolean collapsed(String section) { return section != null && collapsed.contains(section); }
    public void toggleCollapsed(String section) {
        if (section == null || section.isBlank() || collapsed.size() >= 64 && !collapsed.contains(section)) return;
        if (!collapsed.remove(section)) collapsed.add(section);
    }
}
