package com.gtnhrts.rts.api.diag;

import java.util.Objects;

public record DiagnosticField(String key, String labelKey, String value, boolean sensitive) {

    public DiagnosticField {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(labelKey, "labelKey");
        Objects.requireNonNull(value, "value");
    }
}
