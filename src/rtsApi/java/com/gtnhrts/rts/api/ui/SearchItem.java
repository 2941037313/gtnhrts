package com.gtnhrts.rts.api.ui;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public record SearchItem(
        String key,
        String kind,
        List<String> names,
        String modId,
        String iconKey,
        String badgeKey,
        double score) {

    private static final Set<String> KINDS = Set.of("item", "fluid", "recipe", "machine", "page", "blueprint");

    public SearchItem {
        Objects.requireNonNull(key, "key");
        if (key.isEmpty()) {
            throw new IllegalArgumentException("search key must not be empty");
        }
        Objects.requireNonNull(kind, "kind");
        if (!KINDS.contains(kind)) {
            throw new IllegalArgumentException("unknown search item kind: " + kind);
        }
        names = List.copyOf(Objects.requireNonNull(names, "names"));
        if (names.isEmpty()) {
            throw new IllegalArgumentException("search item names must not be empty");
        }
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(iconKey, "iconKey");
        Objects.requireNonNull(badgeKey, "badgeKey");
    }
}
