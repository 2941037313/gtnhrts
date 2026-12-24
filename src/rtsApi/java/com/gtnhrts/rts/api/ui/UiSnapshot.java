package com.gtnhrts.rts.api.ui;

import java.util.Map;
import java.util.Objects;

public record UiSnapshot(String revision, SessionView session, Map<String, Object> sections) {

    public UiSnapshot {
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(session, "session");
        sections = Map.copyOf(Objects.requireNonNull(sections, "sections"));
    }
}
