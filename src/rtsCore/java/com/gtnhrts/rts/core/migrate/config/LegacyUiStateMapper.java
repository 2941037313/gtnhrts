package com.gtnhrts.rts.core.migrate.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Maps only old UI preferences (last page, safe column widths, RTS-owned keybinds) to rts.ui.page.* /
 * rts.keybinds.*. Business caches (tasks, queues, storage, crops, blueprints) are excluded explicitly.
 */
public final class LegacyUiStateMapper {
    @FunctionalInterface
    public interface PreferenceStore {
        String get(String key);
        default void set(String key, String value) { throw new UnsupportedOperationException(); }
        default void delete(String key) { throw new UnsupportedOperationException(); }
    }
    /** In-memory adapter useful to embedders/tests; no filesystem IO in core. */
    public static final class MemoryPreferences implements PreferenceStore {
        private final Map<String, String> values = new LinkedHashMap<>();
        @Override public String get(String key) { return values.get(key); }
        @Override public void set(String key, String value) { values.put(key, value); }
        @Override public void delete(String key) { values.remove(key); }
        public Map<String, String> snapshot() { return Map.copyOf(values); }
    }
    private static final String SAFE_NAME = "[a-z][a-z0-9._-]{0,31}";
    private static final String SAFE_ACTION = "[A-Za-z][A-Za-z0-9._-]{0,31}";
    private final PreferenceStore preferences;
    private final Predicate<String> foreignKeyOccupied;
    private final Map<String, Map<String, String>> pending = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> previous = new LinkedHashMap<>();
    private final java.util.Set<String> rolledBackImports = new java.util.LinkedHashSet<>();

    public LegacyUiStateMapper(PreferenceStore preferences, Predicate<String> foreignKeyOccupied) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.foreignKeyOccupied = foreignKeyOccupied == null ? ignored -> false : foreignKeyOccupied;
        if (preferences instanceof MemoryPreferences) {
            // MemoryPreferences has no overrides to default throw; its interface defaults are overridden above.
        }
    }
    public LegacyUiStateMapper(PreferenceStore preferences) { this(preferences, null); }

    public LegacyConfigReport plan(String importId, long atMs, Map<String, String> state) {
        Objects.requireNonNull(state, "state");
        if (importId == null || !importId.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("invalid importId");
        if (atMs < 0) throw new IllegalArgumentException("negative atMs");
        Map<String, String> candidate = new LinkedHashMap<>();
        previous.put(importId, new LinkedHashMap<>());
        rolledBackImports.remove(importId);
        List<LegacyConfigReport.Entry> entries = new ArrayList<>();
        Map<String, String> unknown = new LinkedHashMap<>();
        for (Map.Entry<String, String> raw : state.entrySet()) {
            String key = raw.getKey().trim();
            String value = raw.getValue() == null ? "" : raw.getValue().trim();
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            if (lower.matches(".*(task|queue|storage|cache|crop|farm|blueprint|production|lp_order|lporder|recovery|account|list|speed).*")) {
                entries.add(new LegacyConfigReport.Entry(key, null, LegacyKeyMap.Destination.UNSUPPORTED,
                        LegacyConfigReport.Status.UNSUPPORTED, "business-state-not-migrated", null, false, false));
                continue;
            }
            String target = null;
            String newValue = value;
            boolean keybind = false;
            try {
                if (key.equals("ui.lastPage") || key.equals("lastPage")) {
                    if (!value.matches(SAFE_NAME)) throw new IllegalArgumentException("invalid-page-name");
                    target = "rts.ui.page.lastPage";
                } else if (key.startsWith("ui.page.")) {
                    String page = key.substring("ui.page.".length());
                    if (!page.matches(SAFE_NAME)) throw new IllegalArgumentException("invalid-page-name");
                    target = "rts.ui.page." + page;
                } else if (key.startsWith("ui.columnWidth.")) {
                    String page = key.substring("ui.columnWidth.".length());
                    if (!page.matches(SAFE_NAME)) throw new IllegalArgumentException("invalid-page-name");
                    int width;
                    try { width = Integer.parseInt(value); } catch (NumberFormatException bad) { throw new IllegalArgumentException("invalid-width"); }
                    if (width < 20 || width > 2000) throw new IllegalArgumentException("width-out-of-range");
                    target = "rts.ui.page." + page + ".width";
                    newValue = Integer.toString(width);
                } else if (key.startsWith("keybind.") || key.startsWith("keybinds.")) {
                    String action = key.substring(key.indexOf('.') + 1);
                    if (!action.matches(SAFE_ACTION)) throw new IllegalArgumentException("invalid-keybind-action");
                    if (!value.matches("[A-Za-z0-9_.:-]{1,32}")) throw new IllegalArgumentException("invalid-keybind-key");
                    target = "rts.keybinds." + action;
                    keybind = true;
                } else if (key.startsWith("keybindings.")) {
                    entries.add(new LegacyConfigReport.Entry(key, null, LegacyKeyMap.Destination.UNSUPPORTED,
                            LegacyConfigReport.Status.UNSUPPORTED, "non-rts-keybindings-not-migrated", null, false, false));
                    continue;
                } else if (key.equals("theme") || key.startsWith("theme.") || key.equals("ui.theme") || key.startsWith("ui.palette")) {
                    entries.add(new LegacyConfigReport.Entry(key, null, LegacyKeyMap.Destination.CONFIG,
                            LegacyConfigReport.Status.UNSUPPORTED, "use-config-theme-map", null, false, false));
                    continue;
                } else {
                    entries.add(new LegacyConfigReport.Entry(key, null, LegacyKeyMap.Destination.UNSUPPORTED,
                            LegacyConfigReport.Status.UNKNOWN, "unknown-ui-state-key", null, false, false));
                    unknown.put(key, "***");
                    continue;
                }
            } catch (IllegalArgumentException invalid) {
                entries.add(new LegacyConfigReport.Entry(key, null, LegacyKeyMap.Destination.PREFERENCE,
                        LegacyConfigReport.Status.REJECTED, invalid.getMessage(), null, false, false));
                continue;
            }
            if (keybind && foreignKeyOccupied.test(newValue)) {
                entries.add(new LegacyConfigReport.Entry(key, target, LegacyKeyMap.Destination.PREFERENCE,
                        LegacyConfigReport.Status.CONFLICT, "keybind-conflict-other-mod", null, false, false));
                continue;
            }
            String existing = preferences.get(target);
            if (existing != null) {
                if (existing.equals(newValue)) {
                    entries.add(new LegacyConfigReport.Entry(key, target, LegacyKeyMap.Destination.PREFERENCE,
                            LegacyConfigReport.Status.SKIPPED_DEFAULT, "already-equal-target", newValue, false, false));
                } else {
                    entries.add(new LegacyConfigReport.Entry(key, target, LegacyKeyMap.Destination.PREFERENCE,
                            LegacyConfigReport.Status.CONFLICT, "target-user-value-preserved", newValue, false, false));
                }
                continue;
            }
            candidate.put(target, newValue);
            previous.get(importId).put(target, null);
            entries.add(new LegacyConfigReport.Entry(key, target, LegacyKeyMap.Destination.PREFERENCE,
                    LegacyConfigReport.Status.MIGRATE, "old-ui-preference", newValue, false, false));
        }
        pending.put(importId, candidate);
        return new LegacyConfigReport(importId, atMs, entries, unknown, true, false, false);
    }

    public LegacyConfigReport apply(LegacyConfigReport plan, boolean confirm) {
        Objects.requireNonNull(plan, "plan");
        if (!confirm) throw new IllegalArgumentException("confirm required");
        if (!plan.applyAllowed() || plan.applied()) throw new IllegalStateException("plan is not applicable");
        Map<String, String> writes = pending.remove(plan.importId());
        if (writes == null) throw new IllegalStateException("no pending UI plan");
        List<LegacyConfigReport.Entry> result = new ArrayList<>();
        for (LegacyConfigReport.Entry entry : plan.entries()) {
            if (entry.status() == LegacyConfigReport.Status.MIGRATE) {
                try {
                    preferences.set(entry.newKey(), (String) entry.value());
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.APPLIED, "preference-applied", entry.value(), false, false));
                } catch (RuntimeException failure) {
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, "preference-write-failed", null, false, false));
                }
            } else result.add(entry);
        }
        return new LegacyConfigReport(plan.importId(), plan.atMs(), result, plan.unknownKeys(), true, true, false);
    }
    public LegacyConfigReport rollback(LegacyConfigReport applied) {
        Objects.requireNonNull(applied, "applied");
        if (!applied.applied() || applied.rolledBack() || rolledBackImports.contains(applied.importId())) {
            throw new IllegalStateException("report is not an applied UI import");
        }
        Map<String, String> prior = previous.getOrDefault(applied.importId(), Map.of());
        List<LegacyConfigReport.Entry> result = new ArrayList<>();
        boolean all = true;
        for (LegacyConfigReport.Entry entry : applied.entries()) {
            if (entry.status() == LegacyConfigReport.Status.APPLIED) {
                try {
                    String old = prior.get(entry.newKey());
                    if (old == null) preferences.delete(entry.newKey()); else preferences.set(entry.newKey(), old);
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.ROLLED_BACK, "preference-restored", null, false, false));
                } catch (RuntimeException failure) {
                    all = false;
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, "preference-rollback-failed", null, false, false));
                }
            } else result.add(entry);
        }
        if (all) { previous.remove(applied.importId()); rolledBackImports.add(applied.importId()); }
        return new LegacyConfigReport(applied.importId(), applied.atMs(), result, applied.unknownKeys(), true, false, all);
    }
}
