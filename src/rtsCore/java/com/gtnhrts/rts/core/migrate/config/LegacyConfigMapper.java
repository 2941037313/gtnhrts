package com.gtnhrts.rts.core.migrate.config;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure deterministic old->new decision engine. Dry-run never writes; apply only uses injected
 * ConfigService/SecretStore; rollback restores previous effective config and deletes secrets
 * created by this import. Raw secret values live only in transient pending maps, never reports.
 */
public final class LegacyConfigMapper {
    private final ConfigService config;
    private final SecretStore secrets;
    private final Map<String, Map<String, String>> pendingSecrets = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> previousValues = new LinkedHashMap<>();
    private final Map<String, Set<String>> writtenSecrets = new LinkedHashMap<>();
    private final Set<String> rolledBackImports = new LinkedHashSet<>();

    public LegacyConfigMapper(ConfigService config, SecretStore secrets) {
        this.config = Objects.requireNonNull(config, "config");
        this.secrets = Objects.requireNonNull(secrets, "secrets");
    }

    public LegacyConfigReport plan(String importId, long atMs, List<LegacyConfigValue> inputs) {
        Objects.requireNonNull(inputs, "inputs");
        if (importId == null || !importId.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("invalid importId");
        if (atMs < 0) throw new IllegalArgumentException("negative atMs");
        pendingSecrets.put(importId, new LinkedHashMap<>());
        previousValues.put(importId, new LinkedHashMap<>());
        writtenSecrets.put(importId, new LinkedHashSet<>());
        rolledBackImports.remove(importId);
        List<LegacyConfigReport.Entry> entries = new ArrayList<>();
        Map<String, String> unknown = new LinkedHashMap<>();
        for (LegacyConfigValue input : inputs) {
            Objects.requireNonNull(input, "input");
            String canonical = LegacyKeyMap.normalizeKey(input.key());
            LegacyKeyMap.Mapping mapping = LegacyKeyMap.find(canonical).orElse(null);
            if (mapping == null) {
                entries.add(new LegacyConfigReport.Entry(canonical, null, LegacyKeyMap.Destination.UNSUPPORTED,
                        LegacyConfigReport.Status.UNKNOWN, "unknown-key", null, false, false));
                unknown.put(canonical, sanitizedUnknown(canonical, input.value(), false));
                continue;
            }
            if (mapping.destination() == LegacyKeyMap.Destination.UNSUPPORTED) {
                entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), null, mapping.destination(),
                        LegacyConfigReport.Status.UNSUPPORTED, mapping.reason(), null, mapping.redactValue(), false));
                unknown.put(mapping.oldKey(), sanitizedUnknown(mapping.oldKey(), input.value(), mapping.redactValue()));
                continue;
            }
            if (mapping.destination() == LegacyKeyMap.Destination.SECRET) {
                String raw = input.value();
                if (raw.isEmpty()) {
                    entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                            LegacyConfigReport.Status.SECRET_MISSING, "empty-secret", null, true, false));
                    continue;
                }
                boolean exists;
                try { exists = secrets.isConfigured(mapping.target()); }
                catch (RuntimeException failure) { exists = false; }
                if (exists) {
                    entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                            LegacyConfigReport.Status.SECRET_EXISTS, "secret-store-already-configured", null, true, false));
                } else {
                    pendingSecrets.get(importId).put(mapping.target(), raw);
                    entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                            LegacyConfigReport.Status.SECRET_MIGRATE, "secret-store-migrate", null, true, false));
                }
                continue;
            }
            if (mapping.destination() != LegacyKeyMap.Destination.CONFIG) {
                entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                        LegacyConfigReport.Status.UNSUPPORTED, "preference-adapter-required", null, false, false));
                unknown.put(mapping.oldKey(), sanitizedUnknown(mapping.oldKey(), input.value(), true));
                continue;
            }
            Object coerced;
            try { coerced = coerce(mapping, input.value()); }
            catch (IllegalArgumentException invalid) {
                entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                        LegacyConfigReport.Status.REJECTED, invalid.getMessage(), null, false, mapping.restartRequired()));
                continue;
            }
            if (sameValue(coerced, mapping.oldDefault())) {
                entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                        LegacyConfigReport.Status.SKIPPED_DEFAULT, "old-default", null, false, mapping.restartRequired()));
                continue;
            }
            if (sameValue(coerced, mapping.newDefault())) {
                entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                        LegacyConfigReport.Status.SKIPPED_DEFAULT, "new-default-or-disabled", coerced, false, mapping.restartRequired()));
                continue;
            }
            Object existing = config.snapshot().values().get(mapping.target());
            if (existing != null) {
                if (Objects.equals(existing, coerced)) {
                    entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                            LegacyConfigReport.Status.SKIPPED_DEFAULT, "already-equal-target", coerced, false, mapping.restartRequired()));
                    continue;
                }
                if (!Objects.equals(existing, mapping.newDefault())) {
                    entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                            LegacyConfigReport.Status.CONFLICT, "target-user-value-preserved", coerced, false, mapping.restartRequired()));
                    continue;
                }
            }
            previousValues.get(importId).put(mapping.target(), existing != null ? existing : mapping.newDefault());
            entries.add(new LegacyConfigReport.Entry(mapping.oldKey(), mapping.target(), mapping.destination(),
                    LegacyConfigReport.Status.MIGRATE, "explicit-old-value", coerced, false, mapping.restartRequired()));
        }
        return new LegacyConfigReport(importId, atMs, entries, unknown, true, false, false);
    }

    private static Object coerce(LegacyKeyMap.Mapping mapping, String raw) {
        String value = raw.trim();
        switch (mapping.type()) {
            case "BOOL": {
                if ("true".equalsIgnoreCase(value)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
                throw new IllegalArgumentException("invalid-boolean");
            }
            case "INT": {
                final long parsed;
                try { parsed = Long.parseLong(value); } catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid-int"); }
                checkRange(mapping, parsed);
                if (mapping.allowed() != null && !mapping.allowed().isEmpty() && !mapping.allowed().contains(Long.toString(parsed))) {
                    throw new IllegalArgumentException("invalid-enum-value");
                }
                if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) throw new IllegalArgumentException("invalid-int");
                return (int) parsed;
            }
            case "DOUBLE": {
                final double parsed;
                try { parsed = Double.parseDouble(value); } catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid-double"); }
                if (!Double.isFinite(parsed)) throw new IllegalArgumentException("non-finite-double");
                checkRange(mapping, parsed);
                return parsed;
            }
            case "STRING": {
                if (value.length() > 256) throw new IllegalArgumentException("string-too-long");
                for (int i = 0; i < value.length(); i++) if (value.charAt(i) < 0x20) throw new IllegalArgumentException("invalid-characters");
                if (mapping.allowed() != null && !mapping.allowed().isEmpty() && !mapping.allowed().contains(value)) {
                    throw new IllegalArgumentException("invalid-enum-value");
                }
                return value;
            }
            default: throw new IllegalArgumentException("unsupported-type");
        }
    }
    private static void checkRange(LegacyKeyMap.Mapping m, double value) {
        if (m.min() != null && value < m.min().doubleValue()) throw new IllegalArgumentException("value-below-min");
        if (m.max() != null && value > m.max().doubleValue()) throw new IllegalArgumentException("value-above-max");
    }
    private static boolean sameValue(Object coerced, Object expected) {
        if (coerced instanceof Number a && expected instanceof Number b) return Double.compare(a.doubleValue(), b.doubleValue()) == 0;
        return Objects.equals(coerced, expected);
    }
    private static String sanitizedUnknown(String key, String raw, boolean forceRedact) {
        String normalized = key.toLowerCase(java.util.Locale.ROOT);
        if (forceRedact || normalized.matches(".*(token|secret|password|passwd|apikey|api_key|api-key|authorization|cookie|credential|prompt).*")
                || normalized.matches("^(team|server)\\..*") || normalized.contains(".server.")
                || raw.contains("://") || raw.matches("(?s).*\\b\\d{1,3}(\\.\\d{1,3}){3}\\b.*")) {
            return "***";
        }
        String printable = raw.replaceAll("[\\p{Cntrl}]", "?");
        return printable.length() > 256 ? printable.substring(0, 253) + "..." : printable;
    }

    public LegacyConfigReport apply(LegacyConfigReport plan, boolean confirm) {
        Objects.requireNonNull(plan, "plan");
        if (!confirm) throw new IllegalArgumentException("confirm required");
        if (!plan.applyAllowed() || plan.applied()) throw new IllegalStateException("plan is not applicable");
        Map<String, String> pending = pendingSecrets.getOrDefault(plan.importId(), Map.of());
        Map<String, Object> previous = previousValues.getOrDefault(plan.importId(), Map.of());
        Set<String> newlyWrittenSecrets = writtenSecrets.computeIfAbsent(plan.importId(), ignored -> new LinkedHashSet<>());
        List<LegacyConfigReport.Entry> result = new ArrayList<>();
        for (LegacyConfigReport.Entry entry : plan.entries()) {
            if (entry.status() == LegacyConfigReport.Status.MIGRATE) {
                ConfigUpdate update;
                try { update = config.set(entry.newKey(), entry.value()); }
                catch (RuntimeException failure) { update = null; }
                if (update != null && update.accepted()) {
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.APPLIED, "config-applied", entry.value(), false, update.restartRequired()));
                } else {
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, update == null ? "config-write-failed" : update.code(),
                            entry.value(), false, entry.restartRequired()));
                }
            } else if (entry.status() == LegacyConfigReport.Status.SECRET_MIGRATE) {
                String raw = pending.get(entry.newKey());
                if (raw == null) {
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, "secret-pending-missing", null, true, false));
                } else {
                    try {
                        secrets.write(entry.newKey(), raw);
                        newlyWrittenSecrets.add(entry.newKey());
                        result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                                LegacyConfigReport.Status.SECRET_APPLIED, "secret-applied", null, true, false));
                    } catch (IOException | RuntimeException failure) {
                        result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                                LegacyConfigReport.Status.REJECTED, "secret-write-failed", null, true, false));
                    }
                }
            } else {
                result.add(entry);
            }
        }
        pendingSecrets.remove(plan.importId());
        return new LegacyConfigReport(plan.importId(), plan.atMs(), result, plan.unknownKeys(), true, true, false);
    }

    public LegacyConfigReport rollback(LegacyConfigReport applied) {
        Objects.requireNonNull(applied, "applied");
        if (!applied.applied() || applied.rolledBack() || rolledBackImports.contains(applied.importId())) {
            throw new IllegalStateException("report is not an applied import");
        }
        Map<String, Object> previous = previousValues.getOrDefault(applied.importId(), Map.of());
        Set<String> importedSecrets = writtenSecrets.getOrDefault(applied.importId(), Set.of());
        List<LegacyConfigReport.Entry> result = new ArrayList<>();
        boolean allRestored = true;
        for (LegacyConfigReport.Entry entry : applied.entries()) {
            if (entry.status() == LegacyConfigReport.Status.APPLIED) {
                Object old = previous.get(entry.newKey());
                boolean restored = false;
                if (old != null) {
                    try { restored = config.set(entry.newKey(), old).accepted(); } catch (RuntimeException ignored) {}
                }
                if (restored) result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                        LegacyConfigReport.Status.ROLLED_BACK, "config-restored", null, false, entry.restartRequired()));
                else {
                    allRestored = false;
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, "config-rollback-failed", null, false, entry.restartRequired()));
                }
            } else if (entry.status() == LegacyConfigReport.Status.SECRET_APPLIED) {
                try {
                    if (importedSecrets.contains(entry.newKey())) secrets.delete(entry.newKey());
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.ROLLED_BACK, "secret-deleted", null, true, false));
                } catch (IOException | RuntimeException failure) {
                    allRestored = false;
                    result.add(new LegacyConfigReport.Entry(entry.oldKey(), entry.newKey(), entry.destination(),
                            LegacyConfigReport.Status.REJECTED, "secret-rollback-failed", null, true, false));
                }
            } else {
                result.add(entry);
            }
        }
        if (allRestored) {
            previousValues.remove(applied.importId());
            writtenSecrets.remove(applied.importId());
            rolledBackImports.add(applied.importId());
        }
        return new LegacyConfigReport(applied.importId(), applied.atMs(), result, applied.unknownKeys(), true, false, allRestored);
    }
}
