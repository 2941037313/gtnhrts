package com.gtnhrts.rts.ui.compat.nei;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Optional NEI presence/version/entry gate. When the probe reports anything other than
 * {@link State#AVAILABLE}, every NEI-originated entry is hidden and never registered; the R2
 * recipe page/search/favorites remain usable without this bridge.
 */
public final class NeiBridge {
    public static final String CODE_NEI_UNAVAILABLE = "RTS-UI-006";
    public static final String MODULE_ID = "ui.nei";
    public static final String PROBE_OPERATION = "nei.probe";
    public static final String TESTED_VERSION = "2.8.171-GTNH";

    private static final Pattern SUPPORTED_VERSION = Pattern.compile("^2\\.8\\.\\d+(-GTNH)?$");
    private static final int MAX_VERSION_LENGTH = 64;

    public enum State {
        /** Supported NEI is present and the optional adapter may be used. */
        AVAILABLE,
        /** NEI is not installed; nothing may be registered or loaded. */
        ABSENT,
        /** NEI is present but its version is outside the supported family. */
        INCOMPATIBLE,
        /** Detection or the optional adapter failed; degrade like absent. */
        FAILED
    }

    /** Immutable probe outcome. {@code detailCode} is a stable, non-localized diagnostic token. */
    public record Detection(State state, String version, String detailCode) {
        public Detection {
            Objects.requireNonNull(state, "state");
            version = version == null ? "" : version;
            detailCode = detailCode == null ? "" : detailCode;
        }

        public static Detection available(String version) {
            return new Detection(State.AVAILABLE, version, "");
        }

        public static Detection absent() {
            return new Detection(State.ABSENT, "", "not-installed");
        }

        public static Detection incompatible(String version, String detailCode) {
            return new Detection(State.INCOMPATIBLE, version, detailCode);
        }

        public static Detection failed(String detailCode) {
            return new Detection(State.FAILED, "", detailCode);
        }
    }

    /** Host-provided probe. Implementations must not throw; a throw is contained by the bridge. */
    @FunctionalInterface
    public interface Probe {
        Detection probe();
    }

    /** A button that the optional NEI adapter may show; never persisted or auto-clicked. */
    public record Button(String id, String labelKey) {
        public Button {
            if (id == null || id.isBlank() || id.length() > 64) {
                throw new IllegalArgumentException("button id required");
            }
            if (labelKey == null || labelKey.isBlank() || labelKey.length() > 128) {
                throw new IllegalArgumentException("button labelKey required");
            }
        }
    }

    @FunctionalInterface
    public interface SelectionSource {
        NeiRecipeActions.Selection selected();
    }

    private final DiagnosticSink diagnostics;
    private final NeiFavorites favorites;
    private final SelectionSource selectionSource;
    private final LinkedHashMap<String, Button> buttons = new LinkedHashMap<>();
    private final Detection detection;
    private long diagnosticSeq;

    public NeiBridge(Probe probe, DiagnosticSink diagnostics) {
        this(probe, diagnostics, null, null);
    }

    public NeiBridge(Probe probe, DiagnosticSink diagnostics, NeiFavorites favorites,
            SelectionSource selectionSource) {
        Objects.requireNonNull(probe, "probe");
        this.diagnostics = diagnostics;
        this.favorites = favorites;
        this.selectionSource = selectionSource;
        this.detection = evaluate(probe);
        reportDetection();
    }

    /**
     * Version gate shared with the optional Forge adapter. Only the 2.8.x NEI API family is
     * supported; the integration was compiled against {@link #TESTED_VERSION}.
     */
    public static Detection classifyVersion(String version) {
        String value = version == null ? "" : version.trim();
        if (value.isEmpty() || value.length() > MAX_VERSION_LENGTH) {
            return Detection.incompatible(value, "version-unreadable");
        }
        if (!SUPPORTED_VERSION.matcher(value).matches()) {
            return Detection.incompatible(value, "version-unsupported");
        }
        return Detection.available(value);
    }

    public static boolean supportsVersion(String version) {
        return classifyVersion(version).state() == State.AVAILABLE;
    }

    private static Detection evaluate(Probe probe) {
        Detection result;
        try {
            result = probe.probe();
        } catch (RuntimeException failure) {
            return Detection.failed("probe-failed:" + failure.getClass().getSimpleName());
        }
        if (result == null) {
            return Detection.failed("probe-returned-null");
        }
        if (result.state() == State.AVAILABLE) {
            return classifyVersion(result.version());
        }
        if (result.state() == State.ABSENT) {
            return new Detection(State.ABSENT, "", result.detailCode().isEmpty() ? "not-installed" : result.detailCode());
        }
        return result;
    }

    private void reportDetection() {
        switch (detection.state()) {
            case AVAILABLE -> {
                // A supported NEI needs no error diagnostic; it is simply available.
            }
            case ABSENT -> emit(CODE_NEI_UNAVAILABLE, Severity.INFO, PROBE_OPERATION,
                    Map.of("state", "ABSENT", "detail", bounded(detection.detailCode())));
            case INCOMPATIBLE -> emit(CODE_NEI_UNAVAILABLE, Severity.WARN, PROBE_OPERATION,
                    Map.of("state", "INCOMPATIBLE", "version", bounded(detection.version()),
                            "detail", bounded(detection.detailCode())));
            case FAILED -> emit(CODE_NEI_UNAVAILABLE, Severity.WARN, PROBE_OPERATION,
                    Map.of("state", "FAILED", "detail", bounded(detection.detailCode())));
        }
    }

    public State state() {
        return detection.state();
    }

    public boolean available() {
        return detection.state() == State.AVAILABLE;
    }

    public String version() {
        return detection.version();
    }

    public Detection detection() {
        return detection;
    }

    public String detailCode() {
        return detection.detailCode();
    }

    /**
     * Registers an optional NEI button for the lifetime of the current NEI session. Unavailable or
     * incompatible NEI never stores a button, so no listener/button can leak into R2 fallback.
     */
    public boolean registerButton(String id, String labelKey) {
        if (!available()) {
            return false;
        }
        if (id == null || id.isBlank() || id.length() > 64 || labelKey == null || labelKey.isBlank()
                || labelKey.length() > 128) {
            return false;
        }
        buttons.putIfAbsent(id, new Button(id, labelKey));
        return true;
    }

    public List<Button> buttons() {
        return List.copyOf(buttons.values());
    }

    /** Called when NEI closes; drops only bridge-owned button registrations, never R2 page state. */
    public boolean onNeiClosed() {
        boolean had = !buttons.isEmpty();
        buttons.clear();
        return had;
    }

    /** Read-only NEI favourites view; never claims success when the bridge or reader is absent. */
    public NeiFavorites.Snapshot readFavorites() {
        if (!available() || favorites == null) {
            return NeiFavorites.Snapshot.unavailable(available() ? "no-reader" : "nei-unavailable");
        }
        NeiFavorites.Snapshot snapshot = favorites.read();
        if (snapshot == null) {
            return NeiFavorites.Snapshot.unreadable("null-snapshot");
        }
        return snapshot;
    }

    /** Current NEI recipe selection, if a supported adapter supplied one; never fabricates one. */
    public Optional<NeiRecipeActions.Selection> selectedRecipe() {
        if (!available() || selectionSource == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(selectionSource.selected());
        } catch (RuntimeException failure) {
            emit(CODE_NEI_UNAVAILABLE, Severity.WARN, "nei.selection",
                    Map.of("detail", "selection-read-failed"));
            return Optional.empty();
        }
    }

    /** Bounded, non-localized diagnostic helper for the other coordinator classes in this package. */
    void report(String reasonCode, Severity severity, String operationId, Map<String, String> fields) {
        emit(reasonCode, severity, operationId, fields);
    }

    private void emit(String reasonCode, Severity severity, String operationId, Map<String, String> fields) {
        if (diagnostics == null) {
            return;
        }
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                safe.put(entry.getKey(), bounded(entry.getValue()));
            }
        }
        try {
            diagnostics.emit(new DiagnosticEvent(++diagnosticSeq, 0L, MODULE_ID, reasonCode, severity,
                    operationId, "", Map.copyOf(safe), "", ""));
        } catch (RuntimeException ignored) {
            // Diagnostics must never break the UI or input path.
        }
    }

    private static String bounded(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 128 ? value : value.substring(0, 128);
    }
}
