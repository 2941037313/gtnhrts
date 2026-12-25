package com.gtnhrts.rts.ui.kit.layout;

import com.gtnhrts.rts.api.ui.Rect;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable result of layout: virtual boxes, overflow ids and RTS-UI-007 validity. */
public record LayoutResult(Map<String, Rect> boxes, List<String> overflowIds, boolean valid,
        String code, double contentWidth, double contentHeight) {
    public LayoutResult {
        boxes = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(boxes, "boxes")));
        overflowIds = List.copyOf(Objects.requireNonNull(overflowIds, "overflowIds"));
    }
    public static final String INVALID_CODE = "RTS-UI-007";
}
