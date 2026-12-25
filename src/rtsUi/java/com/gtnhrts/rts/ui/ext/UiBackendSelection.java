package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ui.UiBackend;
import java.util.Objects;

/** Immutable startup selection; backend is null iff no UI is usable and fallback is present. */
public record UiBackendSelection(String configuredId, UiBackend backend, NoUiFallback fallback, boolean restartRequired) {
    public UiBackendSelection {
        Objects.requireNonNull(configuredId, "configuredId");
        if ((backend == null) == (fallback == null)) throw new IllegalArgumentException("exactly one of backend/fallback must exist");
    }
    public boolean uiAvailable() { return backend != null && backend.available(); }
    public String id() { return backend == null ? "" : backend.id(); }
}
