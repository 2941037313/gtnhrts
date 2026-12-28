package com.gtnhrts.rts.ui.page.storage;

import java.util.List;
import java.util.Objects;

/** Read-only region rule view. Geometry is intentionally absent: regions are referenced by id only. */
public final class StorageRegionView {
    public enum RuleMode { ALLOW, DENY, PASSIVE }
    public enum ListMode { NONE, WHITELIST, BLACKLIST }

    public record Region(String regionId, RuleMode rule, int priority, ListMode listMode, boolean enabled,
            List<String> targetKeys, boolean passiveProtection) {
        public Region {
            if (regionId == null || regionId.isBlank()) throw new IllegalArgumentException("regionId");
            Objects.requireNonNull(rule, "rule");
            Objects.requireNonNull(listMode, "listMode");
            if (priority < 0) throw new IllegalArgumentException("priority must be >= 0");
            targetKeys = List.copyOf(Objects.requireNonNull(targetKeys, "targetKeys"));
        }
        public boolean passive() { return rule == RuleMode.PASSIVE || passiveProtection; }
    }

    public record Snapshot(String revision, List<Region> regions, boolean available, boolean readOnly) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            regions = List.copyOf(Objects.requireNonNull(regions, "regions"));
            for (Region region : regions) Objects.requireNonNull(region, "region");
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), true, false);
    private boolean unavailable;

    public StorageRegionView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

    public Snapshot refresh() {
        Snapshot next;
        try { next = source.read(); } catch (RuntimeException failure) { next = null; }
        if (next == null) { unavailable = true; return snapshot; }
        snapshot = next;
        unavailable = !next.available();
        return snapshot;
    }

    public Snapshot snapshot() { return snapshot; }
    public boolean unavailable() { return unavailable; }
    public boolean readOnly() { return unavailable || snapshot.readOnly(); }
    public List<Region> visible(StorageViewState state) {
        if (unavailable) return List.of();
        String filter = state == null ? "" : state.filter(StorageViewState.FILTER_MODE);
        if (filter.isEmpty()) return snapshot.regions();
        try {
            RuleMode mode = RuleMode.valueOf(filter);
            return snapshot.regions().stream().filter(region -> region.rule() == mode).toList();
        } catch (IllegalArgumentException notThisDomain) {
            return snapshot.regions();
        }
    }
    public List<Region> regions() { return snapshot.regions(); }
    public Region find(String regionId) {
        for (Region region : snapshot.regions()) if (region.regionId().equals(regionId)) return region;
        return null;
    }
    public String placeholderKey() {
        if (unavailable) return "rts.ui.storage.policy.unknown";
        return snapshot.regions().isEmpty() ? "rts.ui.storage.state.outcomeUnknown" : "";
    }
    public static String ruleKey(RuleMode mode) {
        if (mode == null) return "rts.ui.storage.policy.unknown";
        return switch (mode) {
            case ALLOW -> "rts.ui.storage.policy.allow";
            case DENY -> "rts.ui.storage.policy.deny";
            case PASSIVE -> "rts.ui.storage.policy.passive";
        };
    }
    public static String listModeName(ListMode mode) { return mode == null ? "NONE" : mode.name(); }
}
