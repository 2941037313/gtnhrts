package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.Objects;

/** One virtual-pixel transform shared by drawing, hit-testing, wheel and drag; no cached physical layout. */
public final class HostViewport {
    private final DiagnosticSink sink;
    private Viewport current;
    private boolean fallbackSegment;
    private int fallbackDiagnostics;
    private long generation;

    public HostViewport(DiagnosticSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /** UiScaleFrame's 1280x720 design grid; cancel vanilla's independent GUI scale only once. */
    public static double commanderDpr(int width, int height, double guiScale) {
        double ratio = Math.min(width / 1280d, height / 720d);
        double pixels = ratio < .85 ? Math.max(.65, ratio) : ratio < 1.12 ? 1 : Math.min(2.5, ratio);
        return pixels / Math.max(1, guiScale);
    }

    /** Rebuild on framebuffer, GUI scale, DPR, fullscreen or font.scale change; same-frame result. */
    public Viewport update(double framebufferW, double framebufferH, double guiScale, double dpr) {
        Viewport next = Viewport.of(framebufferW, framebufferH, guiScale, dpr);
        generation++;
        current = next;
        if (next.fallback() && !fallbackSegment) {
            fallbackSegment = true;
            fallbackDiagnostics++;
            emitFallback();
        } else if (!next.fallback()) {
            fallbackSegment = false;
        }
        return next;
    }

    public Viewport viewport() {
        Viewport value = current;
        if (value == null) throw new IllegalStateException("RTS-UI-007");
        return value;
    }

    public long generation() {
        return generation;
    }

    public int fallbackDiagnostics() {
        return fallbackDiagnostics;
    }

    public Viewport.Point screenToUi(double x, double y) {
        return viewport().screenToUi(x, y);
    }

    public Viewport.Point uiToScreen(double x, double y) {
        return viewport().uiToScreen(x, y);
    }

    public Rect overlayToScreen(Rect uiBounds) {
        return viewport().uiRectToScreen(uiBounds);
    }

    private void emitFallback() {
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("reason", "viewportFallback");
        fields.put("generation", Long.toString(generation));
        try {
            sink.emit(new DiagnosticEvent(0L, 0L, "ui.host", Viewport.FALLBACK_CODE, Severity.WARN,
                    "rts.ui.host.renderError", "ui-host", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }
}
