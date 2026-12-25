package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.host.*;
import com.gtnhrts.rts.ui.kit.canvas.*;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import java.util.*;

/**
 * Standalone unified overlay host: P104 layer stack is the only order source, P106 Canvas2D/
 * DrawList/HitTester/TextLayout are the drawing/hit primitives. P107 currently exposes no
 * overlay render hook, so this class is callable by a future host integration but McUiHost does
 * not yet call it (CONTRACT-GAP, never claimed end-to-end).
 */
public final class OverlayHost implements AutoCloseable {
    private final UiRuntime runtime;
    private final ThemeStyle theme;
    private final TextMeasurer text;
    private final DiagnosticSink diagnostics;
    private final HostViewport viewport;
    private final OverlayViewState state;
    private final MapProjectionAdapter.Factory projectionFactory;
    private final OverlayInputConsumer consumer;
    private boolean registered, closed;
    private DrawList lastFrame;
    private String lastKey = "";
    private OverlayFrameBudget lastBudget;
    private final Set<String> frameDiagnosticReasons = new LinkedHashSet<>();
    private boolean reportedProjection, reportedPaintError, reportedInvalid;

    public OverlayHost(UiRuntime runtime, ThemeStyle theme, TextMeasurer text, DiagnosticSink diagnostics,
            HostViewport viewport, OverlayViewState state) {
        this(runtime, theme, text, diagnostics, viewport, state, null);
    }
    /** Explicit projection port (caller supplies a real P026/P087 adapter or a neutral fixture); no snapshot schema is invented. */
    public OverlayHost(UiRuntime runtime, ThemeStyle theme, TextMeasurer text, DiagnosticSink diagnostics,
            HostViewport viewport, OverlayViewState state, MapProjectionAdapter.Factory projectionFactory) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.theme = Objects.requireNonNull(theme, "theme");
        this.text = Objects.requireNonNull(text, "text");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.viewport = Objects.requireNonNull(viewport, "viewport");
        this.state = state == null ? OverlayViewState.memory() : state;
        this.projectionFactory = projectionFactory;
        this.consumer = new OverlayInputConsumer(runtime, this.state, OverlayActionHandler.NONE, diagnostics, this::invalidate);
        try { registered = runtime.registerInputConsumer(InputOwner.OVERLAY, consumer); }
        catch (RuntimeException failure) { registered = false; diag("RTS-UI-003", "overlayRegisterFailed"); }
    }
    /** P107 HostServices adapter; callers must only invoke when the host UI backend is available. */
    public static OverlayHost attach(HostServices services, HostViewport viewport, OverlayViewState state) {
        Objects.requireNonNull(services, "services");
        return new OverlayHost(services.runtime(), services.theme(), services.text(), services.diagnostics(), viewport, state);
    }
    public static OverlayHost attach(HostServices services, HostViewport viewport, OverlayViewState state,
            MapProjectionAdapter.Factory projectionFactory) {
        Objects.requireNonNull(services, "services");
        return new OverlayHost(services.runtime(), services.theme(), services.text(), services.diagnostics(), viewport, state, projectionFactory);
    }
    public OverlayInputConsumer inputConsumer() { return consumer; }
    public OverlayViewState viewState() { return state; }
    public boolean registered() { return registered; }
    public boolean available() { return registered && !closed; }
    public void invalidate() { lastKey = ""; lastFrame = null; }
    public boolean publish(Overlay overlay) {
        if (closed || overlay == null || !valid(overlay) || !OverlayZOrder.aligned(overlay)) {
            if (overlay != null && !OverlayZOrder.aligned(overlay)) diag("RTS-UI-003", "publisherSlotMisaligned");
            return false;
        }
        try {
            if (!runtime.publishOverlay(overlay)) return false;
            invalidate(); return true;
        } catch (RuntimeException failure) { diag("RTS-UI-003", "publishFailed"); return false; }
    }
    public boolean remove(String id) {
        if (closed || id == null) return false;
        try {
            if (!runtime.removeOverlay(id)) return false;
            if (id.equals(state.selectedMarker())) state.selectMarker("");
            invalidate(); return true;
        } catch (RuntimeException failure) { return false; }
    }
    public int clearOwner(PageId owner) {
        if (closed || owner == null) return 0;
        try {
            int removed = runtime.clearOverlays(owner);
            if (removed > 0) { state.selectMarker(""); invalidate(); }
            return removed;
        } catch (RuntimeException failure) { return 0; }
    }
    public DrawList paint() { return paint(runtime.snapshot()); }
    public DrawList paint(UiSnapshot snapshot) {
        if (closed || snapshot == null) return new DrawList(List.of());
        Viewport vp;
        try { vp = viewport.viewport(); } catch (RuntimeException failure) { diag("RTS-UI-007", "viewportUnavailable"); return new DrawList(List.of()); }
        String key = snapshot.revision() + "|" + runtime.revisionNumber() + "|" + snapshot.session().sessionGeneration()
                + "|" + vp.uiWidth() + "x" + vp.uiHeight() + "@" + vp.pixelsPerUiUnit() + "|" + theme.id();
        if (key.equals(lastKey) && lastFrame != null) return lastFrame;
        if (lastKey.isEmpty() || !key.equals(lastKey)) { reportedProjection = false; reportedPaintError = false; reportedInvalid = false; }
        frameDiagnosticReasons.clear();
        List<DrawOp> allOps = new ArrayList<>();
        OverlayFrameBudget budget = new OverlayFrameBudget();
        MapProjectionAdapter projection = null;
        boolean projectionTried = false, failed = false;
        Rect viewportRect = new Rect(0.0d, 0.0d, vp.uiWidth(), vp.uiHeight());
        for (Overlay overlay : runtime.layers().overlays()) {
            if (!state.visible(overlay)) continue;
            if (!valid(overlay) || !OverlayZOrder.aligned(overlay)) { failed |= true; diagOnce("RTS-UI-003", "invalidOverlayId"); continue; }
            if (!budget.acceptOverlay()) { budget.markTruncated(); break; }
            boolean mapKind = overlay.kind() == OverlayKind.MAP_REGION || overlay.kind() == OverlayKind.MAP_PATH
                    || overlay.kind() == OverlayKind.MAP_MARKER || overlay.kind() == OverlayKind.MAP_LABEL;
            if (mapKind) {
                if (!projectionTried) {
                    projectionTried = true;
                    try { projection = projectionFactory == null ? null : projectionFactory.create(vp); }
                    catch (RuntimeException invalid) { projection = null; }
                }
                if (projection == null) { failed |= true; diagOnce("RTS-UI-007", "mapUnavailable"); continue; }
            }
            Canvas2D piece = new Canvas2D(vp.uiWidth(), vp.uiHeight());
            Rect clipped = intersect(overlay.screenBounds(), viewportRect);
            if (clipped == null) continue;
            try {
                piece.pushClip(clipped);
                switch (overlay.kind()) {
                    case HUD -> HudOverlay.paint(piece, overlay, theme, text);
                    case ISLAND -> IslandOverlay.paint(piece, overlay, theme, text, state.islandExpanded());
                    case NOTIFICATION -> NotificationOverlay.paint(piece, overlay, theme, text, state.muted());
                    case MAP_REGION -> MapRegionOverlay.paint(piece, overlay, projection, theme, budget);
                    case MAP_MARKER -> {
                        if (overlay.data().containsKey("state") || "PROJECTION".equalsIgnoreCase(String.valueOf(overlay.data().get("markerKind"))))
                            ProjectionOverlay.paint(piece, overlay, projection, theme, text, budget);
                        else MapMarkerOverlay.paint(piece, overlay, projection, theme, budget,
                                overlay.id().equals(state.selectedMarker()));
                    }
                    case MAP_LABEL -> MapLabelOverlay.paint(piece, overlay, projection, theme, text, budget);
                    case MAP_PATH -> MapPathOverlay.paint(piece, overlay, projection, theme, budget);
                    case POPUP, SCREEN_MODAL -> {
                        piece.fillRoundRect(overlay.screenBounds(), theme.argb(com.gtnhrts.rts.ui.core.theme.ThemeKeys.BG_PANEL),
                                theme.metric(com.gtnhrts.rts.ui.core.theme.ThemeKeys.RADIUS_MD));
                        piece.strokeRoundRect(overlay.screenBounds(), theme.argb(com.gtnhrts.rts.ui.core.theme.ThemeKeys.BORDER),
                                theme.metric(com.gtnhrts.rts.ui.core.theme.ThemeKeys.BORDER_WIDTH),
                                theme.metric(com.gtnhrts.rts.ui.core.theme.ThemeKeys.RADIUS_MD));
                    }
                }
                piece.popClip();
                if (!piece.invalidOps().isEmpty()) throw new IllegalStateException("invalid canvas op");
                allOps.addAll(piece.ops());
            } catch (RuntimeException failure) {
                failed = true; diagOnce("RTS-UI-001", "paintFailed");
            }
        }
        if (budget.truncated()) diagOnce("RTS-UI-001", "frameTruncated");
        if (failed && lastFrame != null) return lastFrame;
        DrawList result = new DrawList(allOps);
        lastFrame = result; lastKey = key; lastBudget = budget;
        return result;
    }
    public OverlayFrameBudget lastFrameBudget() { return lastBudget; }
    public boolean lastFrameHadDiagnostic(String reasonContains) {
        if (reasonContains == null) return false;
        for (String reason : frameDiagnosticReasons) if (reason.contains(reasonContains)) return true;
        return false;
    }
    public void onFocusLost() { consumer.reset(); try { runtime.inputRouter().onFocusLost(); } catch (RuntimeException ignored) { } invalidate(); }
    public void onScreenClosed() { consumer.reset(); try { runtime.inputRouter().onScreenClosed(); } catch (RuntimeException ignored) { } invalidate(); }
    public void onWorldChanged() { state.selectMarker(""); consumer.reset(); try { runtime.inputRouter().onPageChanged(); } catch (RuntimeException ignored) { } invalidate(); }
    public void onDimensionChanged() { onWorldChanged(); }
    public void onEmergencyStop() { consumer.reset(); try { runtime.inputRouter().onEmergencyStop(); } catch (RuntimeException ignored) { } invalidate(); }
    @Override public void close() {
        if (closed) return;
        closed = true; consumer.reset(); lastFrame = null; lastKey = "";
        if (registered) { try { runtime.unregisterInputConsumer(InputOwner.OVERLAY); } catch (RuntimeException ignored) { } registered = false; }
    }
    public void dispose() { close(); }
    private boolean valid(Overlay overlay) {
        if (overlay == null || overlay.id().isEmpty() || !Double.isFinite(overlay.zOrder())) return false;
        if (overlay.modal() && overlay.passThrough()) { diag("RTS-UI-003", "modalPassThrough"); return false; }
        if (overlay.passThrough() && overlay.kind() != OverlayKind.HUD) { diag("RTS-UI-003", "passThroughNonHud"); return false; }
        Rect b = overlay.screenBounds();
        if (b == null || !Double.isFinite(b.x()) || !Double.isFinite(b.y()) || !Double.isFinite(b.w()) || !Double.isFinite(b.h())) {
            diag("RTS-UI-003", "invalidBounds"); return false;
        }
        return true;
    }
    private static Rect intersect(Rect a, Rect b) {
        if (a == null || b == null) return null;
        double l = Math.max(a.x(), b.x()), t = Math.max(a.y(), b.y());
        double r = Math.min(a.x() + a.w(), b.x() + b.w()), d = Math.min(a.y() + a.h(), b.y() + b.h());
        return r > l && d > t ? new Rect(l, t, r - l, d - t) : null;
    }
    private void diagOnce(String code, String reason) {
        if (!frameDiagnosticReasons.add(reason)) return;
        diag(code, reason);
    }
    private void diag(String code, String reason) {
        if (diagnostics == null) return;
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.overlay", code, Severity.WARN,
                    "rts.ui.overlay.overlay.stale", "ui-overlay", Map.of("reason", reason), null, null));
        } catch (RuntimeException ignored) { }
    }
}
