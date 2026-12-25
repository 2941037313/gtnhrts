package com.gtnhrts.rts.autocore.search;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** One public/vetted searchable record submitted by a source; never private player data. */
public record SearchRecord(String kind, String key, List<String> names, String modId, String iconKey,
        String badgeKey) {
    public static final Set<String> KINDS = Set.of("item", "fluid", "recipe", "machine", "page", "blueprint");

    public SearchRecord {
        if (!KINDS.contains(kind)) {
            throw new IllegalArgumentException("unsupported search kind");
        }
        if (key == null || key.isBlank() || key.length() > 512) {
            throw new IllegalArgumentException("search key must be non-blank and at most 512 chars");
        }
        key = key.trim();
        Objects.requireNonNull(names, "names");
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String cleaned = SearchTokenizer.display(name);
            if (cleaned.length() > 256) {
                throw new IllegalArgumentException("search name too long");
            }
            unique.add(cleaned);
            if (unique.size() > 64) {
                throw new IllegalArgumentException("too many names for one search record");
            }
        }
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("search record needs at least one name");
        }
        names = List.copyOf(new ArrayList<>(unique));
        if (modId == null || modId.isBlank() || modId.length() > 64) {
            throw new IllegalArgumentException("modId must be non-blank and at most 64 chars");
        }
        modId = modId.trim().toLowerCase(java.util.Locale.ROOT);
        iconKey = iconKey == null ? "" : iconKey.trim();
        badgeKey = badgeKey == null ? "" : badgeKey.trim();
        if (iconKey.length() > 256 || badgeKey.length() > 256) {
            throw new IllegalArgumentException("icon/badge key too long");
        }
    }
}
