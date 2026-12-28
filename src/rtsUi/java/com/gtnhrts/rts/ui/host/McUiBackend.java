package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiBackend;
import com.gtnhrts.rts.api.ui.UiHost;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.gui.FontRenderer;

/**
 * Default P107 UiBackend. It owns no UI state of its own: P104 UiRuntime is the reducer and the
 * P108 scene builder is the only view source. Zero/ambiguous scene provider makes it unavailable.
 */
public final class McUiBackend implements UiBackend {
    public static final String ID = "default";
    private final HostServices services; private final UiRuntime runtime; private final HostSceneBuilder scene;
    private final DiagnosticSink diagnostics; private final McUiHost ownHost; private final boolean sceneAttached;
    private UiHost attached; private boolean enabled = true;
    public McUiBackend(HostServices services, HostSceneBuilder scene, FontRenderer font, DiagnosticSink diagnostics) {
        this.services = Objects.requireNonNull(services); this.runtime = services.runtime(); this.scene = scene;
        this.diagnostics = Objects.requireNonNull(diagnostics);
        McUiHost candidate = null; boolean attachedScene = false;
        if (scene == null) diag("sceneMissing");
        else if (font == null) diag("fontUnavailable");
        else {
            try {
                // P108 providers receive the whitelisted services exactly once at construction.
                scene.attach(services, services.state()); attachedScene = true;
                candidate = new McUiHost(services, scene, font, diagnostics);
            } catch (RuntimeException failure) {
                try { scene.dispose(); } catch (RuntimeException ignored) { }
                candidate = null; attachedScene = false; diag("sceneAttachFailed");
            }
        }
        this.ownHost = candidate; this.sceneAttached = attachedScene && candidate != null;
    }
    @Override public String id() { return ID; }
    @Override public synchronized boolean available() { return enabled && sceneAttached && ownHost != null && ownHost.available(); }
    @Override public UiState state() { return runtime.state(); }
    public McUiHost host() { return ownHost; }
    @Override public synchronized void attach(UiHost host) {
        if (!available()) return; attached = host == null ? ownHost : host;
    }
    @Override public synchronized void detach() {
        attached = null; if (ownHost != null) ownHost.closeScreen();
    }
    public synchronized void setEnabled(boolean on) {
        if (!on && ownHost != null) ownHost.closeScreen(); enabled = on; if (!on) diag("disabled");
    }
    @Override public UiInputReply onInput(UiInputEvent event) {
        if (!available()) return world();
        try { return ownHost.routeInput(event); }
        catch (RuntimeException failure) { return new UiInputReply(true, InputOwner.PAGE, true, true, false, false, false); }
    }
    @Override public synchronized void tick(long tick) {
        services.commands().tick(tick); if (ownHost != null) ownHost.onTick(tick);
    }
    private static UiInputReply world() { return new UiInputReply(false, InputOwner.WORLD, false, false, false, false, false); }
    private void diag(String reason) {
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.host", "RTS-UI-001", Severity.WARN, "rts.ui.host.backendUnavailable", "ui-host", Map.of("reason", reason), null, null)); } catch (RuntimeException ignored) { }
    }
}
