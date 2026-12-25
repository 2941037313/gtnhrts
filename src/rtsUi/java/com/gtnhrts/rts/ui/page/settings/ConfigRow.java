package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.config.ConfigType;
import java.util.Objects;

/** Read-only row for settings UI. SECRET values are always the constant mask, never a raw value. */
public record ConfigRow(String key, String labelKey, ConfigType type, Object value, boolean secretConfigured,
        Object min, Object max, boolean restartRequired, String error) {
    public ConfigRow {
        Objects.requireNonNull(key); Objects.requireNonNull(labelKey); Objects.requireNonNull(type);
        if (key.isEmpty() || labelKey.isEmpty()) throw new IllegalArgumentException("row keys must not be empty");
        if (type == ConfigType.SECRET) { value = com.gtnhrts.rts.core.diag.Redactor.MASK; error = error == null ? "" : error; }
        else if (error == null) error = "";
    }
}
