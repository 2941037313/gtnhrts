package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/** P108 scene seam. No scene implementation is shipped by P107; discovery is unique or unavailable. */
public interface HostSceneBuilder {
    record RenderFrame(Viewport viewport, ThemeStyle theme, TextMeasurer text, long snapshotRevision,
            com.gtnhrts.rts.api.ui.Rect window) {
        public RenderFrame(Viewport viewport, ThemeStyle theme, TextMeasurer text, long snapshotRevision) {
            this(viewport, theme, text, snapshotRevision, null);
        }
        public RenderFrame { Objects.requireNonNull(viewport); Objects.requireNonNull(theme); Objects.requireNonNull(text); if (snapshotRevision < 0) throw new IllegalArgumentException("snapshotRevision must be >= 0"); }
    }
    void attach(HostServices services, UiState state);
    DrawList buildScene(RenderFrame frame);
    /** P107 host tick forwarded to the scene; true means page-owned local state changed and needs a redraw. */
    default boolean tick(long clientTick) { return false; }
    default void dispose() { }
    /** Zero or multiple providers are unavailable (RTS-UI-001), never a random/default guess. */
    static HostSceneBuilder loadUnique(ClassLoader loader, DiagnosticSink diagnostics) {
        try {
            ServiceLoader<HostSceneBuilder> service = ServiceLoader.load(HostSceneBuilder.class, loader == null ? HostSceneBuilder.class.getClassLoader() : loader);
            List<HostSceneBuilder> found = new ArrayList<>(); for (HostSceneBuilder b : service) if (b != null) found.add(b);
            if (found.size() == 1) return found.get(0);
            if (diagnostics != null) {
                String reason = found.isEmpty() ? "sceneMissing" : "sceneAmbiguous";
                try { diagnostics.emit(new com.gtnhrts.rts.api.diag.DiagnosticEvent(0L, 0L, "ui.host", "RTS-UI-001", com.gtnhrts.rts.api.diag.Severity.WARN, "rts.ui.host.backendUnavailable", "ui-host", java.util.Map.of("reason", reason, "count", Integer.toString(found.size())), null, null)); } catch (RuntimeException ignored) { }
            }
            return null;
        } catch (ServiceConfigurationError | RuntimeException unavailable) {
            if (diagnostics != null) { try { diagnostics.emit(new com.gtnhrts.rts.api.diag.DiagnosticEvent(0L, 0L, "ui.host", "RTS-UI-001", com.gtnhrts.rts.api.diag.Severity.WARN, "rts.ui.host.backendUnavailable", "ui-host", java.util.Map.of("reason", "sceneProviderError"), null, null)); } catch (RuntimeException ignored) { } }
            return null;
        }
    }
}
