package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.ui.core.runtime.PageStateStore;
import java.util.*;

/**
 * Local-only overlay switches persisted as prefixed filters of an existing page's P104 state.
 * No new PageId, business data, coordinates or credentials are written. If no P104 store is
 * supplied the same state lives in memory only (documented seam limitation).
 */
public final class OverlayViewState {
    public static final String NAME = "overlay";
    private static final String PREFIX = NAME + ".";
    private final PageStateStore store;
    private final PageId page;
    private final DiagnosticSink diagnostics;
    private boolean hudEnabled = true;
    private boolean islandExpanded, muted, regionVisible = true, pathVisible = true, markerVisible = true,
            labelVisible = true, oreVisible = true, containerVisible = true;
    private String selectedMarker = "";
    private final Set<String> collapsed = new LinkedHashSet<>();
    private OverlayViewState(PageStateStore store, PageId page, DiagnosticSink diagnostics) {
        this.store = store; this.page = page; this.diagnostics = diagnostics;
        load();
    }
    public static OverlayViewState memory() { return new OverlayViewState(null, null, null); }
    public static OverlayViewState persisted(PageStateStore store, PageId existingPage, DiagnosticSink diagnostics) {
        return new OverlayViewState(Objects.requireNonNull(store, "store"), Objects.requireNonNull(existingPage, "existingPage"), diagnostics);
    }
    private void load() {
        if (store == null || page == null) return;
        try {
            Map<String, String> f = store.state(page).filters();
            hudEnabled = bool(f, "hud.enabled", true); islandExpanded = bool(f, "island.expanded", false);
            muted = bool(f, "notification.muted", false); regionVisible = bool(f, "map.region", true);
            pathVisible = bool(f, "map.path", true); markerVisible = bool(f, "map.marker", true);
            labelVisible = bool(f, "map.label", true); oreVisible = bool(f, "map.ore", true);
            containerVisible = bool(f, "map.container", true);
            selectedMarker = f.getOrDefault(PREFIX + "selectedMarker", "");
            String c = f.getOrDefault(PREFIX + "collapsed", "");
            if (!c.isEmpty()) for (String value : c.split(",")) if (!value.isEmpty() && collapsed.size() < 64) collapsed.add(value);
        } catch (RuntimeException failure) {
            defaults(); diag("RTS-UI-004", "rts.ui.overlay.overlay.stale", "loadFailed");
        }
    }
    private static boolean bool(Map<String, String> f, String key, boolean fallback) {
        String v = f.get(PREFIX + key); return v == null ? fallback : "true".equals(v);
    }
    private void defaults() {
        hudEnabled = true; islandExpanded = false; muted = false; regionVisible = true; pathVisible = true;
        markerVisible = true; labelVisible = true; oreVisible = true; containerVisible = true; selectedMarker = ""; collapsed.clear();
    }
    private void save(String key, Object value) {
        if (store == null || page == null) return;
        try {
            if (value == null) store.removeFilter(page, PREFIX + key); else store.setFilter(page, PREFIX + key, String.valueOf(value));
        } catch (RuntimeException failure) { diag("RTS-UI-004", "rts.ui.overlay.overlay.stale", "saveFailed"); }
    }
    private void diag(String code, String key, String reason) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.overlay", code, Severity.WARN, key, "ui-overlay",
                Map.of("reason", reason), null, null)); } catch (RuntimeException ignored) { }
    }
    public boolean hudEnabled() { return hudEnabled; }
    public void setHudEnabled(boolean value) { hudEnabled = value; save("hud.enabled", value); }
    public boolean islandExpanded() { return islandExpanded; }
    public void setIslandExpanded(boolean value) { islandExpanded = value; save("island.expanded", value); }
    public boolean toggleIslandExpanded() { setIslandExpanded(!islandExpanded); return islandExpanded; }
    public boolean muted() { return muted; }
    public void setMuted(boolean value) { muted = value; save("notification.muted", value); }
    public boolean regionVisible() { return regionVisible; }
    public boolean pathVisible() { return pathVisible; }
    public boolean markerVisible() { return markerVisible; }
    public boolean labelVisible() { return labelVisible; }
    public boolean oreVisible() { return oreVisible; }
    public boolean containerVisible() { return containerVisible; }
    public void setRegionVisible(boolean value) { regionVisible = value; save("map.region", value); }
    public void setPathVisible(boolean value) { pathVisible = value; save("map.path", value); }
    public void setMarkerVisible(boolean value) { markerVisible = value; save("map.marker", value); }
    public void setLabelVisible(boolean value) { labelVisible = value; save("map.label", value); }
    public void setOreVisible(boolean value) { oreVisible = value; save("map.ore", value); }
    public void setContainerVisible(boolean value) { containerVisible = value; save("map.container", value); }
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
    public boolean visible(com.gtnhrts.rts.api.ui.Overlay overlay) {
        Object kind = overlay == null ? null : overlay.data().get("markerKind");
        String markerKind = kind instanceof String s ? s : "";
        return overlay != null && layerVisible(overlay.kind()) && (overlay.kind() != OverlayKind.MAP_MARKER
                || !"ORE".equalsIgnoreCase(markerKind) || oreVisible)
                && (overlay.kind() != OverlayKind.MAP_MARKER
                || !"CONTAINER".equalsIgnoreCase(markerKind) || containerVisible);
    }
    public String selectedMarker() { return selectedMarker; }
    public void selectMarker(String id) { selectedMarker = id == null ? "" : id; save("selectedMarker", selectedMarker); }
    public boolean collapsed(String section) { return section != null && collapsed.contains(section); }
    public void toggleCollapsed(String section) {
        if (section == null || section.isBlank() || collapsed.size() >= 64 && !collapsed.contains(section)) return;
        if (!collapsed.remove(section)) collapsed.add(section);
        save("collapsed", String.join(",", collapsed));
    }
}
