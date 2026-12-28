package com.gtnhrts.rts.ui.compat.nei;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Read-only NEI favourites compatibility. R2 favourites are authoritative: an import is only a
 * deterministic, explicit plan that adds absent keys through a caller-supplied P110 command sink.
 * Conflicts are reported and never overwritten. No NEI file format is read or written here.
 */
public final class NeiFavorites {
    public enum SourceStatus {
        READY,
        UNAVAILABLE,
        UNREADABLE
    }

    public record Snapshot(SourceStatus status, String revision, List<NeiEntry> entries, String detailCode) {
        public Snapshot {
            Objects.requireNonNull(status, "status");
            revision = revision == null ? "" : revision;
            entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
            detailCode = detailCode == null ? "" : detailCode;
        }

        public static Snapshot unavailable(String detailCode) {
            return new Snapshot(SourceStatus.UNAVAILABLE, "", List.of(), detailCode);
        }

        public static Snapshot unreadable(String detailCode) {
            return new Snapshot(SourceStatus.UNREADABLE, "", List.of(), detailCode);
        }

        public boolean readable() {
            return status == SourceStatus.READY;
        }
    }

    /** Optional NEI adapter port; the bridge only calls it when NEI is available. */
    @FunctionalInterface
    public interface ReadPort {
        Snapshot read();
    }

    /** Test/host-facing explicit import command; implementations must never auto-confirm. */
    @FunctionalInterface
    public interface ImportSink {
        boolean add(NeiEntry entry);
    }

    /** Optional write surface; {@link #writable()} is false when NEI exposes no safe API. */
    public interface ExportPort {
        boolean writable();

        boolean add(NeiEntry entry);
    }

    public record Conflict(String key, String r2Value, String neiValue) {
        public Conflict {
            key = key == null ? "" : key;
            r2Value = r2Value == null ? "" : r2Value;
            neiValue = neiValue == null ? "" : neiValue;
        }
    }

    public record ImportPlan(SourceStatus sourceStatus, String revision, String detailCode,
            List<NeiEntry> additions, List<NeiEntry> alreadyPresent, List<Conflict> conflicts,
            List<String> skipped) {
        public ImportPlan {
            Objects.requireNonNull(sourceStatus, "sourceStatus");
            revision = revision == null ? "" : revision;
            detailCode = detailCode == null ? "" : detailCode;
            additions = List.copyOf(Objects.requireNonNull(additions, "additions"));
            alreadyPresent = List.copyOf(Objects.requireNonNull(alreadyPresent, "alreadyPresent"));
            conflicts = List.copyOf(Objects.requireNonNull(conflicts, "conflicts"));
            skipped = List.copyOf(Objects.requireNonNull(skipped, "skipped"));
        }

        public static ImportPlan none(SourceStatus status, String detailCode) {
            return new ImportPlan(status, "", detailCode, List.of(), List.of(), List.of(), List.of());
        }

        public boolean hasAdditions() {
            return !additions.isEmpty();
        }
    }

    public enum ApplyStatus {
        IMPORTED,
        NOTHING_TO_IMPORT,
        UNAVAILABLE,
        UNREADABLE,
        REJECTED
    }

    public record ApplyResult(ApplyStatus status, List<String> acceptedKeys, List<String> rejectedKeys,
            String detailCode) {
        public ApplyResult {
            Objects.requireNonNull(status, "status");
            acceptedKeys = List.copyOf(Objects.requireNonNull(acceptedKeys, "acceptedKeys"));
            rejectedKeys = List.copyOf(Objects.requireNonNull(rejectedKeys, "rejectedKeys"));
            detailCode = detailCode == null ? "" : detailCode;
        }

        public boolean complete() {
            return status == ApplyStatus.IMPORTED;
        }
    }

    public enum ExportStatus {
        EXPORTED,
        PARTIAL,
        EMPTY,
        UNSUPPORTED,
        REJECTED
    }

    public record ExportResult(ExportStatus status, List<String> exportedKeys, List<String> rejectedKeys) {
        public ExportResult {
            Objects.requireNonNull(status, "status");
            exportedKeys = List.copyOf(Objects.requireNonNull(exportedKeys, "exportedKeys"));
            rejectedKeys = List.copyOf(Objects.requireNonNull(rejectedKeys, "rejectedKeys"));
        }
    }

    private final ReadPort port;

    public NeiFavorites(ReadPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    /** Missing/unreadable sources are explicit states, never an empty favourites list. */
    public Snapshot read() {
        Snapshot snapshot;
        try {
            snapshot = port.read();
        } catch (RuntimeException failure) {
            return Snapshot.unreadable("read-failed");
        }
        if (snapshot == null) {
            return Snapshot.unreadable("null-snapshot");
        }
        if (snapshot.status() == SourceStatus.READY) {
            for (NeiEntry entry : snapshot.entries()) {
                if (entry == null) {
                    return Snapshot.unreadable("null-entry");
                }
            }
        }
        return snapshot;
    }

    /**
     * Builds a read-only import plan against the given R2 favourites. Existing R2 keys are never
     * overwritten; same key with different kind/recipe value is a conflict, identical is already
     * present. Invalid NEI entries are skipped and reported, not silently imported.
     */
    public ImportPlan plan(Collection<NeiEntry> r2Favorites) {
        Snapshot snapshot = read();
        if (snapshot.status() != SourceStatus.READY) {
            return new ImportPlan(snapshot.status(), snapshot.revision(), snapshot.detailCode(),
                    List.of(), List.of(), List.of(), List.of());
        }
        LinkedHashMap<String, NeiEntry> r2ByKey = new LinkedHashMap<>();
        if (r2Favorites != null) {
            for (NeiEntry existing : r2Favorites) {
                if (existing == null || existing.key() == null || existing.key().isBlank()) {
                    continue;
                }
                r2ByKey.putIfAbsent(existing.key(), existing);
            }
        }
        List<NeiEntry> additions = new ArrayList<>();
        List<NeiEntry> alreadyPresent = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        LinkedHashMap<String, NeiEntry> seen = new LinkedHashMap<>();
        int index = 0;
        for (NeiEntry entry : snapshot.entries()) {
            String label = entry == null || entry.key() == null || entry.key().isBlank()
                    ? "entry[" + index + "]" : entry.key();
            index++;
            if (entry == null || entry.key().isBlank() || entry.kind() == NeiEntry.Kind.QUANTITY) {
                skipped.add(label);
                continue;
            }
            NeiEntry priorNei = seen.get(entry.key());
            if (priorNei != null) {
                if (priorNei.signature().equals(entry.signature())) {
                    skipped.add(entry.key());
                } else {
                    conflicts.add(new Conflict(entry.key(), describe(priorNei), describe(entry)));
                }
                continue;
            }
            seen.put(entry.key(), entry);
            NeiEntry existingR2 = r2ByKey.get(entry.key());
            if (existingR2 != null) {
                if (existingR2.signature().equals(entry.signature())) {
                    alreadyPresent.add(entry);
                } else {
                    conflicts.add(new Conflict(entry.key(), describe(existingR2), describe(entry)));
                }
                continue;
            }
            additions.add(entry);
        }
        return new ImportPlan(SourceStatus.READY, snapshot.revision(), snapshot.detailCode(),
                additions, alreadyPresent, conflicts, skipped);
    }

    /**
     * Applies the plan's additions once each through the supplied command sink. There is no retry
     * and no optimistic favourite mutation; a false/throw is reported as rejected.
     */
    public ApplyResult apply(ImportPlan plan, ImportSink sink) {
        if (plan == null) {
            return new ApplyResult(ApplyStatus.REJECTED, List.of(), List.of(), "missing-plan");
        }
        if (plan.sourceStatus() == SourceStatus.UNAVAILABLE) {
            return new ApplyResult(ApplyStatus.UNAVAILABLE, List.of(), List.of(), plan.detailCode());
        }
        if (plan.sourceStatus() != SourceStatus.READY) {
            return new ApplyResult(ApplyStatus.UNREADABLE, List.of(), List.of(), plan.detailCode());
        }
        if (plan.additions().isEmpty()) {
            return new ApplyResult(ApplyStatus.NOTHING_TO_IMPORT, List.of(), List.of(), plan.detailCode());
        }
        if (sink == null) {
            return new ApplyResult(ApplyStatus.REJECTED, List.of(),
                    plan.additions().stream().map(NeiEntry::key).toList(), "no-sink");
        }
        LinkedHashSet<String> accepted = new LinkedHashSet<>();
        LinkedHashSet<String> rejected = new LinkedHashSet<>();
        for (NeiEntry entry : plan.additions()) {
            boolean ok;
            try {
                ok = sink.add(entry);
            } catch (RuntimeException failure) {
                ok = false;
            }
            if (ok) {
                accepted.add(entry.key());
            } else {
                rejected.add(entry.key());
            }
        }
        ApplyStatus status = rejected.isEmpty() ? ApplyStatus.IMPORTED : ApplyStatus.REJECTED;
        return new ApplyResult(status, List.copyOf(accepted), List.copyOf(rejected), "");
    }

    /**
     * Explicit export to an optional NEI-provided write API. When the adapter cannot write
     * through a public NEI API the result is UNSUPPORTED and nothing is touched.
     */
    public ExportResult export(Collection<NeiEntry> selected, ExportPort exportPort) {
        if (selected == null || selected.isEmpty()) {
            return new ExportResult(ExportStatus.EMPTY, List.of(), List.of());
        }
        if (exportPort == null) {
            return new ExportResult(ExportStatus.UNSUPPORTED, List.of(), List.of());
        }
        boolean writable;
        try {
            writable = exportPort.writable();
        } catch (RuntimeException failure) {
            writable = false;
        }
        if (!writable) {
            return new ExportResult(ExportStatus.UNSUPPORTED, List.of(), List.of());
        }
        List<String> exported = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        for (NeiEntry entry : selected) {
            if (entry == null || entry.kind() == NeiEntry.Kind.QUANTITY) {
                if (entry != null) {
                    rejected.add(entry.key());
                }
                continue;
            }
            boolean ok;
            try {
                ok = exportPort.add(entry);
            } catch (RuntimeException failure) {
                ok = false;
            }
            if (ok) {
                exported.add(entry.key());
            } else {
                rejected.add(entry.key());
            }
        }
        if (exported.isEmpty() && rejected.isEmpty()) {
            return new ExportResult(ExportStatus.EMPTY, List.of(), List.of());
        }
        ExportStatus status = rejected.isEmpty() ? ExportStatus.EXPORTED
                : exported.isEmpty() ? ExportStatus.REJECTED : ExportStatus.PARTIAL;
        return new ExportResult(status, exported, rejected);
    }

    private static String describe(NeiEntry entry) {
        return entry.kind().wire() + "|" + entry.recipeKey();
    }
}
