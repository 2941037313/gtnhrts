package com.gtnhrts.rts.addons.crops.driver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only lineage view; unlike measured inventory this is never stock/reservation/plan supply. */
public record CropSeedBankView(List<SeedEntry> entries) {
    public record SeedEntry(String itemKey, String species, String source, String evidence, long observedAtTick) {
        public SeedEntry {
            requireText(itemKey, "itemKey", 256);
            requireText(species, "species", 160);
            requireText(source, "source", 160);
            requireText(evidence, "evidence", 256);
            if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
        }

        private static void requireText(String value, String name, int max) {
            Objects.requireNonNull(value, name);
            if (value.isBlank() || value.length() > max) throw new IllegalArgumentException("invalid " + name);
        }
    }

    public CropSeedBankView {
        Objects.requireNonNull(entries, "entries");
        LinkedHashMap<String, SeedEntry> unique = new LinkedHashMap<>();
        for (SeedEntry entry : entries) {
            Objects.requireNonNull(entry, "entry");
            unique.putIfAbsent(entry.itemKey() + "\u0000" + entry.source(), entry);
        }
        List<SeedEntry> sorted = new ArrayList<>(unique.values());
        sorted.sort(Comparator.comparing(SeedEntry::itemKey).thenComparing(SeedEntry::source));
        entries = List.copyOf(sorted);
    }

    public static CropSeedBankView empty() {
        return new CropSeedBankView(List.of());
    }

    public boolean contains(String itemKey, String source) {
        for (SeedEntry entry : entries) {
            if (entry.itemKey().equals(itemKey) && entry.source().equals(source)) return true;
        }
        return false;
    }

    public boolean hasStockAuthority() {
        return false;
    }

    /** Event-sourced confirmed evidence append; duplicate key+source is idempotent, never overwrites history. */
    public CropSeedBankView append(SeedEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (contains(entry.itemKey(), entry.source())) return this;
        ArrayList<SeedEntry> next = new ArrayList<>(entries);
        next.add(entry);
        return new CropSeedBankView(next);
    }

    public Map<String, Integer> asStockMap() {
        return Map.of();
    }
}
