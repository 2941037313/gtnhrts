package com.gtnhrts.rts.ui.page.settings;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable view snapshot produced from models; contains no secret/raw values. */
public record SettingsPageState(List<String> tabs, int activeTab, List<Section> sections, List<ModuleRow> modules,
        boolean dirty, List<FieldError> errors, boolean restartRequired, DiagnosticsExportView.ExportPreview exportPreview) {
    public record Section(String id, String labelKey, List<ConfigRow> rows) {
        public Section { Objects.requireNonNull(id); Objects.requireNonNull(labelKey); rows = List.copyOf(Objects.requireNonNull(rows)); }
    }
    public record FieldError(String key, String code, String messageKey) {
        public FieldError { Objects.requireNonNull(key); Objects.requireNonNull(code); Objects.requireNonNull(messageKey); }
    }
    public SettingsPageState {
        tabs = List.copyOf(Objects.requireNonNull(tabs)); sections = List.copyOf(Objects.requireNonNull(sections));
        modules = List.copyOf(Objects.requireNonNull(modules)); errors = List.copyOf(Objects.requireNonNull(errors));
        Objects.requireNonNull(exportPreview);
    }
}
