package com.gtnhrts.rts.ui.page.settings;

import java.util.List;
import java.util.Objects;

/** One selectable export section. redactedFields are field categories, never field values. */
public record ExportRow(String kind, boolean selected, long size, List<String> redactedFields) {
    public ExportRow {
        Objects.requireNonNull(kind); if (kind.isEmpty() || size < 0L) throw new IllegalArgumentException("export row");
        redactedFields = List.copyOf(Objects.requireNonNull(redactedFields));
    }
}
