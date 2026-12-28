package com.gtnhrts.rts.ui.page.storage;

import java.util.List;
import java.util.Objects;

/** Read-only list/passive policy facts; source order and priorities are never re-judged here. */
public final class StoragePolicyView {
    public enum Mode { ALLOW, DENY, PASSIVE }

    public record Rule(String listId, String targetKind, String targetKey, Mode mode, int priority, boolean enabled) {
        public Rule {
            if (listId == null || listId.isBlank() || targetKind == null || targetKind.isBlank()
                    || targetKey == null || targetKey.isBlank()) throw new IllegalArgumentException("rule identity");
            Objects.requireNonNull(mode, "mode");
            if (priority < 0) throw new IllegalArgumentException("priority must be >= 0");
        }
        public boolean passive() { return mode == Mode.PASSIVE; }
    }

    public record Snapshot(String revision, List<Rule> rules, boolean available, boolean readOnly) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
            for (Rule rule : rules) Objects.requireNonNull(rule, "rule");
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), true, false);
    private boolean unavailable;

    public StoragePolicyView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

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
    public List<Rule> visible(StorageViewState state) {
        if (unavailable) return List.of();
        String mode = state == null ? "" : state.filter(StorageViewState.FILTER_MODE);
        if (mode.isEmpty()) return snapshot.rules();
        try {
            Mode wanted = Mode.valueOf(mode);
            return snapshot.rules().stream().filter(rule -> rule.mode() == wanted).toList();
        } catch (IllegalArgumentException notThisDomain) {
            return snapshot.rules();
        }
    }
    public List<Rule> rules() { return snapshot.rules(); }
    public String placeholderKey() {
        if (unavailable) return "rts.ui.storage.policy.unknown";
        return snapshot.rules().isEmpty() ? "rts.ui.storage.state.outcomeUnknown" : "";
    }
    public static String modeKey(Mode mode) {
        if (mode == null) return "rts.ui.storage.policy.unknown";
        return switch (mode) {
            case ALLOW -> "rts.ui.storage.policy.allow";
            case DENY -> "rts.ui.storage.policy.deny";
            case PASSIVE -> "rts.ui.storage.policy.passive";
        };
    }
    public static String passiveNoticeKey() { return "rts.ui.storage.policy.passive"; }
}
