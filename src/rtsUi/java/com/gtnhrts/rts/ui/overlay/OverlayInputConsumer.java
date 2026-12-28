package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.kit.hit.*;
import java.util.*;
import org.lwjgl.input.Keyboard;

/**
 * Single P104 OVERLAY consumer. P104 routes only the top interactive layer here; higher owners
 * (IME/TEXT_FIELD/MODAL/POPUP/NEI) never enter. All actions are local UI state/P104 layer
 * operations; no business command can be sent through this port.
 */
public final class OverlayInputConsumer implements InputConsumer {
    private final UiRuntime runtime;
    private final OverlayViewState state;
    private final OverlayActionHandler actions;
    private final DiagnosticSink diagnostics;
    private final Runnable invalidate;
    private String hoverId = "", pressedId = "";
    public OverlayInputConsumer(UiRuntime runtime, OverlayViewState state, OverlayActionHandler actions,
            DiagnosticSink diagnostics, Runnable invalidate) {
        this.runtime = Objects.requireNonNull(runtime, "runtime"); this.state = Objects.requireNonNull(state, "state");
        this.actions = actions == null ? OverlayActionHandler.NONE : actions;
        this.diagnostics = diagnostics; this.invalidate = invalidate == null ? () -> { } : invalidate;
    }
    public String hoverId() { return hoverId; }
    public String pressedId() { return pressedId; }
    public void reset() { hoverId = ""; pressedId = ""; }
    private static UiInputReply unhandled(boolean release) {
        return new UiInputReply(false, InputOwner.OVERLAY, false, false, false, release, false);
    }
    private static UiInputReply handled(boolean capture, boolean release) {
        return new UiInputReply(true, InputOwner.OVERLAY, true, false, capture, release, false);
    }
    private HitTester tester() {
        HitTester tester = new HitTester();
        Optional<Overlay> top = runtime.layers().topInteractive();
        if (top.isEmpty()) return tester;
        Overlay o = top.get();
        if (o.kind() == OverlayKind.POPUP || o.kind() == OverlayKind.SCREEN_MODAL) return tester;
        Rect b = o.screenBounds();
        if (o.kind() == OverlayKind.ISLAND || o.kind() == OverlayKind.MAP_MARKER)
            tester.add(new HitRegion("overlay:" + o.id(), b, b, o.zOrder(), true));
        else if (o.kind() == OverlayKind.NOTIFICATION) {
            double pad = Math.max(3.0d, Math.min(5.0d, b.h() * 0.2d));
            double close = Math.min(Math.max(8.0d, b.h() - pad * 2.0d), 18.0d);
            Rect box = new Rect(b.x() + b.w() - close - pad, b.y() + pad, close, close);
            tester.add(new HitRegion("overlay:" + o.id() + ":close", box, box, o.zOrder(), true));
        }
        return tester;
    }
    @Override public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.OVERLAY || event == null) return unhandled(false);
        if (event.kind() == UiInputKind.FOCUS_LOST) { reset(); return unhandled(true); }
        if (event.kind() == UiInputKind.KEY_DOWN && event.keyCode() == Keyboard.KEY_ESCAPE) {
            Optional<Overlay> top = runtime.layers().topInteractive();
            if (top.isEmpty() || top.get().kind() == OverlayKind.POPUP || top.get().kind() == OverlayKind.SCREEN_MODAL)
                return unhandled(false);
            Overlay closed = top.get(); reset();
            try { runtime.removeOverlay(closed.id()); } catch (RuntimeException failure) { return unhandled(false); }
            state.selectMarker(""); actions.handle("overlay.escape", closed.id()); invalidate.run();
            return handled(false, true);
        }
        if (event.kind() == UiInputKind.MOUSE_MOVE) {
            Optional<HitRegion> hit = tester().hit(event.mouseX() + 0.5d, event.mouseY() + 0.5d);
            hoverId = hit.map(HitRegion::id).orElse("");
            return hit.isPresent() ? handled(false, false) : unhandled(false);
        }
        if (event.kind() == UiInputKind.MOUSE_DOWN) {
            Optional<HitRegion> hit = tester().hit(event.mouseX() + 0.5d, event.mouseY() + 0.5d);
            if (hit.isEmpty()) { reset(); return unhandled(false); }
            hoverId = hit.get().id(); pressedId = hit.get().id();
            return handled(true, false);
        }
        if (event.kind() == UiInputKind.MOUSE_UP) {
            String pressed = pressedId; pressedId = "";
            if (pressed.isEmpty()) { hoverId = ""; return unhandled(false); }
            Optional<HitRegion> hit = tester().hit(event.mouseX() + 0.5d, event.mouseY() + 0.5d);
            hoverId = hit.map(HitRegion::id).orElse("");
            if (hit.isPresent() && hit.get().id().equals(pressed)) {
                activate(pressed);
                hoverId = "";
            }
            return handled(false, true);
        }
        return unhandled(false);
    }
    private void activate(String regionId) {
        String id = regionId.startsWith("overlay:") ? regionId.substring("overlay:".length()) : regionId;
        boolean close = id.endsWith(":close");
        if (close) id = id.substring(0, id.length() - ":close".length());
        final String overlayId = id;
        Optional<Overlay> found = runtime.layers().overlays().stream().filter(o -> o.id().equals(overlayId)).findFirst();
        if (found.isEmpty()) return;
        Overlay overlay = found.get();
        try {
            if (overlay.kind() == OverlayKind.ISLAND) {
                state.toggleIslandExpanded(); actions.handle("island.toggle", overlayId);
            } else if (overlay.kind() == OverlayKind.NOTIFICATION && close) {
                runtime.removeOverlay(overlayId); actions.handle("notification.dismiss", overlayId);
            } else if (overlay.kind() == OverlayKind.MAP_MARKER) {
                state.selectMarker(overlayId); actions.handle("map.selectMarker", overlayId);
            }
        } catch (RuntimeException failure) {
            diag("inputCallbackFailed");
        } finally { invalidate.run(); }
    }
    private void diag(String reason) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.overlay", "RTS-UI-003", Severity.WARN,
                "rts.ui.overlay.error.bounds", "ui-overlay", Map.of("reason", reason), null, null)); }
        catch (RuntimeException ignored) { }
    }
}
