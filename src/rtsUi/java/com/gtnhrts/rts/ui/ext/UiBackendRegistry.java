package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.*;
import java.util.*;

/**
 * Single-backend startup selection. Reads the configured id once (restart required to change),
 * discovers providers through ServiceLoader, never switches at runtime or catches core input.
 */
public final class UiBackendRegistry {
    @FunctionalInterface public interface BackendConfig { String backendId(); }
    public static final BackendConfig DEFAULT_CONFIG = () -> "default";
    private final List<UiBackend> providers;
    private final DiagnosticSink diagnostics;
    private final String configuredId;
    private UiBackendSelection selection;
    private boolean attached;
    private boolean providerFailure;
    public UiBackendRegistry(ClassLoader loader, BackendConfig config, DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics;
        this.configuredId = normalize(config == null ? null : config.backendId());
        List<UiBackend> loaded = new ArrayList<>();
        try {
            ServiceLoader<UiBackend> service = ServiceLoader.load(UiBackend.class, loader == null ? UiBackend.class.getClassLoader() : loader);
            for (UiBackend backend : service) if (backend != null) loaded.add(backend);
        } catch (ServiceConfigurationError | RuntimeException failure) { providerFailure = true; }
        this.providers = Collections.unmodifiableList(loaded);
    }
    /** Deterministic injection seam for neutral tests; production uses the ServiceLoader constructor. */
    public UiBackendRegistry(List<UiBackend> providers, BackendConfig config, DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics;
        this.configuredId = normalize(config == null ? null : config.backendId());
        this.providers = providers == null ? List.of() : List.copyOf(providers);
    }
    private static String normalize(String value) { return value == null || value.isBlank() ? "default" : value.trim(); }
    public String configuredId() { return configuredId; }
    public boolean restartRequired() { return true; }
    /** Runtime change request is always refused; caller must restart with a new process configuration. */
    public boolean requestRuntimeSwitch(String nextId) { return false; }
    public synchronized UiBackendSelection select() {
        if (selection != null) return selection;
        if (providerFailure) return fallback("providerLoadFailed", true);
        if (providers.isEmpty()) return fallback("none", false);
        List<UiBackend> matching = new ArrayList<>();
        for (UiBackend backend : providers) if (backend != null && configuredId.equals(backend.id())) matching.add(backend);
        if (matching.isEmpty()) {
            if ("default".equals(configuredId) && providers.size() == 1) matching.add(providers.get(0));
            else return fallback(providers.size() > 1 ? "conflict" : "targetMissing", providers.size() > 1);
        }
        if (matching.size() != 1) return fallback("conflict", true);
        UiBackend candidate = matching.get(0);
        if (candidate.id() == null || candidate.id().isBlank()) return fallback("invalidId", false);
        if (!candidate.available()) return fallback("unavailable", false);
        selection = new UiBackendSelection(configuredId, candidate, null, false);
        return selection;
    }
    /** Attaches once after selection; attach failure leaves report-only fallback and no registration. */
    public synchronized UiBackendSelection attach(UiHost host) {
        UiBackendSelection current = select();
        if (current.fallback() != null) return current;
        if (host == null) return fallback("hostMissing", false);
        if (attached) return current;
        try {
            current.backend().attach(host); attached = true;
        } catch (RuntimeException failure) {
            try { current.backend().detach(); } catch (RuntimeException ignored) { }
            attached = false;
            return fallback("attachFailed", false);
        }
        return current;
    }
    public synchronized void detach() {
        if (!attached || selection == null || selection.backend() == null) { attached = false; return; }
        try { selection.backend().detach(); } finally { attached = false; }
    }
    public synchronized boolean attached() { return attached; }
    public synchronized UiBackendSelection selection() { return selection; }
    private UiBackendSelection fallback(String reason, boolean conflict) {
        NoUiFallback fallback = NoUiFallback.report(diagnostics, reason);
        selection = new UiBackendSelection(configuredId, null, fallback, false);
        return selection;
    }
}
