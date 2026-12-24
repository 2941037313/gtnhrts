package com.gtnhrts.rts.core.diag;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ExportEnvironment(String appVersion, List<String> scopes, long configRevision,
        Map<String, Object> configValues, List<ModuleExport> modules) {
    public ExportEnvironment {
        Objects.requireNonNull(appVersion, "appVersion");
        scopes = List.copyOf(Objects.requireNonNull(scopes, "scopes"));
        Objects.requireNonNull(configValues, "configValues");
        configValues = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(configValues));
        modules = List.copyOf(Objects.requireNonNull(modules, "modules"));
    }
}
