package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.migrate.ConflictPolicy;
import com.gtnhrts.rts.api.migrate.ImportConflict;
import com.gtnhrts.rts.api.migrate.ImportDecision;
import com.gtnhrts.rts.api.migrate.ImportDiagnostic;
import com.gtnhrts.rts.api.migrate.ImportKind;
import com.gtnhrts.rts.api.migrate.ImportKindPolicy;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.api.migrate.ImportReport;
import com.gtnhrts.rts.api.migrate.ImportSource;
import com.gtnhrts.rts.api.migrate.ImportSummary;
import com.gtnhrts.rts.api.migrate.Importer;
import com.gtnhrts.rts.core.store.StoreFileOps;
import com.gtnhrts.rts.core.store.DataStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Offline, read-only migration orchestration: discover, dry-run digest, gated apply and rollback. */
public final class ImportFramework {
    private final StoreFileOps ops;
    private final SourceScanner scanner;
    private final DataStore dataStore;
    private final ImportRegistry registry;
    private final BackupStore backups;
    private final DiagnosticSink diagnostics;
    private final Clock clock;
    private final Map<String, ScopeId> scopes = new LinkedHashMap<>();
    private final Map<String, DryRunState> dryRuns = new LinkedHashMap<>();
    private final Map<String, AppliedState> applied = new LinkedHashMap<>();
    private Path lastRoot;
    private List<FileSnapshot> lastSnapshots = List.of();
    private List<String> lastWarnings = List.of();

    public ImportFramework(StoreFileOps ops, DataStore dataStore, ImportRegistry registry, BackupStore backups,
            DiagnosticSink diagnostics, Clock clock) {
        this(ops, dataStore, registry, backups, diagnostics, clock, new SourceScanner(ops));
    }
    public ImportFramework(StoreFileOps ops, DataStore dataStore, ImportRegistry registry, BackupStore backups,
            DiagnosticSink diagnostics, Clock clock, SourceScanner scanner) {
        this.ops = Objects.requireNonNull(ops, "ops");
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.backups = Objects.requireNonNull(backups, "backups");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        registerScope(ScopeId.global());
    }
    public void registerScope(ScopeId id) { scopes.put(ScopeKey.of(id).value(), id); }
    String scopeKey(ScopeId id) { return ScopeKey.of(id).value(); }
    DataStore dataStore() { return dataStore; }

    public List<ImportSource> discover(Path sourceRoot) {
        Objects.requireNonNull(sourceRoot, "sourceRoot");
        lastRoot = sourceRoot.toAbsolutePath().normalize();
        SourceScanner.ScanOutcome outcome = LegacyPaths.isDiagnosticLogOnly(lastRoot)
                ? new SourceScanner.ScanOutcome(List.of(), List.of("diagnostic-logs-ignored"))
                : scanner.scan(lastRoot);
        lastSnapshots = outcome.files();
        lastWarnings = outcome.warnings();
        List<ImportSource> result = new ArrayList<>();
        for (FileSnapshot snapshot : lastSnapshots) {
            result.add(new ImportSource(lastRoot.getFileName() == null ? "legacy" : lastRoot.getFileName().toString(),
                    lastRoot, extension(snapshot.relativePath()), snapshot.bytes(), snapshot.sha256(), true, List.of()));
        }
        if (result.isEmpty()) {
            result.add(new ImportSource(lastRoot.getFileName() == null ? "legacy" : lastRoot.getFileName().toString(),
                    lastRoot, "", 0L, "", lastWarnings.isEmpty(), lastWarnings));
        }
        return List.copyOf(result);
    }
    private static String extension(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot + 1);
    }
    private static EnumMap<ImportKind, Integer> zero() {
        EnumMap<ImportKind, Integer> map = new EnumMap<>(ImportKind.class);
        for (ImportKind kind : ImportKind.values()) map.put(kind, 0);
        return map;
    }
    private ScopeId requireScope(String targetScope) {
        if (targetScope == null || targetScope.isBlank()) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.migrate.targetScopeRequired");
        }
        ScopeId id = scopes.get(targetScope);
        if (id == null || !ScopeKey.of(id).value().equals(targetScope)) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.migrate.targetScopeNotRegistered");
        }
        return id;
    }

    public ImportReport dryRun(String importId, ImportDecision decision) {
        Objects.requireNonNull(decision, "decision");
        if (!Objects.equals(importId, decision.importId())) throw new IllegalArgumentException("importId mismatch");
        if (decision.mode() != ImportMode.DRY_RUN) throw new IllegalArgumentException("dryRun requires DRY_RUN mode");
        if (lastRoot == null) throw new IllegalStateException("discover must run before dryRun");
        ScopeId target = requireScope(decision.targetScope());
        long atMs = Math.max(0L, clock.millis());
        EnumMap<ImportKind, Integer> files = zero();
        EnumMap<ImportKind, Integer> records = zero();
        EnumMap<ImportKind, Integer> accepted = zero();
        EnumMap<ImportKind, Integer> skipped = zero();
        EnumMap<ImportKind, Integer> conflicts = zero();
        EnumMap<ImportKind, Integer> rejected = zero();
        List<ImportConflict> conflictList = new ArrayList<>();
        List<ImportDiagnostic> diagnosticsOut = new ArrayList<>();
        for (String warning : lastWarnings) {
            String code = warning.startsWith("file-too-large") || warning.startsWith("file-count-limit")
                    ? "RTS-DATA-003" : "RTS-DATA-001";
            diagnosticsOut.add(ImportDiagnostic.warn(code, "rts.core.migrate.scannerWarning", "", warning));
        }
        boolean missingImporter = false;
        for (ImportKind kind : ImportKind.values()) {
            if (decision.kinds().get(kind) != ImportKindPolicy.IMPORT) continue;
            Optional<Importer> found = registry.find(kind);
            if (found.isEmpty()) {
                missingImporter = true;
                diagnosticsOut.add(ImportDiagnostic.error("RTS-DATA-006", "rts.core.migrate.importerMissing",
                        "", kind.name()));
                rejected.put(kind, 1);
                continue;
            }
            files.put(kind, lastSnapshots.size());
            ImportSession session = new ImportSession(this, importId, kind, ImportMode.DRY_RUN, atMs, lastRoot,
                    target, decision.onConflict(), diagnostics);
            try {
                List<ImportDiagnostic> returned = found.get().dryRun(session);
                session.addDiagnostics(returned);
            } catch (Throwable failure) {
                session.addDiagnostic(ImportDiagnostic.error("RTS-DATA-001", "rts.core.migrate.dryRunFailed",
                        kind.name(), failure.getClass().getSimpleName()));
                int rejectedNow = Math.max(1, session.rejectedCount());
                rejected.put(kind, rejected.get(kind) + rejectedNow);
            }
            records.put(kind, session.recordsCount());
            accepted.put(kind, session.reportedAcceptedForDryRun());
            skipped.put(kind, session.skippedCount());
            conflicts.put(kind, session.conflictCount());
            rejected.put(kind, rejected.get(kind) + session.rejectedCount());
            diagnosticsOut.addAll(session.diagnosticsOut());
            conflictList.addAll(session.conflicts());
        }
        boolean badScan = lastWarnings.stream().anyMatch(w -> w.startsWith("unreadable") || w.startsWith("scan-failed")
                || w.startsWith("file-too-large") || w.startsWith("file-count-limit"));
        boolean allowed = !missingImporter && !badScan && rejected.values().stream().mapToInt(Integer::intValue).sum() == 0;
        ImportReport base = new ImportReport(importId, atMs, sourcesFromSnapshots(), files, records, accepted, skipped,
                conflicts, rejected, conflictList, diagnosticsOut, "", allowed);
        String digest = digest(base, decision);
        ImportReport report = new ImportReport(importId, atMs, base.sources(), files, records, accepted, skipped,
                conflicts, rejected, conflictList, diagnosticsOut, digest, allowed);
        dryRuns.put(importId, new DryRunState(digest, target, decision.onConflict(), decision.kinds(), lastRoot,
                lastSnapshots, report));
        return report;
    }

    private List<ImportSource> sourcesFromSnapshots() {
        List<ImportSource> result = new ArrayList<>();
        String label = lastRoot == null || lastRoot.getFileName() == null ? "legacy" : lastRoot.getFileName().toString();
        for (FileSnapshot snapshot : lastSnapshots) {
            result.add(new ImportSource(label, lastRoot, extension(snapshot.relativePath()), snapshot.bytes(),
                    snapshot.sha256(), true, List.of()));
        }
        if (result.isEmpty() && !lastWarnings.isEmpty()) {
            result.add(new ImportSource(label, lastRoot, "", 0L, "", false, lastWarnings));
        }
        return List.copyOf(result);
    }

    private static String digest(ImportReport report, ImportDecision decision) {
        StringBuilder text = new StringBuilder("rts.import.dryrun.v1\n");
        text.append(report.importId()).append('\n').append(decision.targetScope()).append('\n')
                .append(decision.onConflict()).append('\n');
        for (ImportKind kind : ImportKind.values()) {
            text.append(kind).append(':').append(decision.kinds().get(kind)).append(':')
                    .append(report.files().get(kind)).append(':').append(report.records().get(kind)).append(':')
                    .append(report.accepted().get(kind)).append(':').append(report.skipped().get(kind)).append(':')
                    .append(report.conflicts().get(kind)).append(':').append(report.rejected().get(kind)).append('\n');
        }
        for (ImportSource source : report.sources()) {
            text.append("S:").append(source.rootLabel()).append(':').append(source.format()).append(':')
                    .append(source.bytes()).append(':').append(source.sha256()).append(':').append(source.readable()).append('\n');
        }
        for (ImportConflict conflict : report.conflictList()) {
            text.append("C:").append(conflict.kind()).append(':').append(conflict.sourceKey()).append(':')
                    .append(conflict.targetKey()).append(':').append(conflict.reason()).append('\n');
        }
        for (ImportDiagnostic diagnostic : report.diagnostics()) {
            text.append("D:").append(diagnostic.code()).append(':').append(diagnostic.severity()).append(':')
                    .append(diagnostic.messageKey()).append(':').append(diagnostic.sourceFile()).append(':')
                    .append(diagnostic.recordKey()).append('\n');
        }
        return "sha256:" + ImportCodec.sha256(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    public ImportReport apply(ImportDecision decision) {
        Objects.requireNonNull(decision, "decision");
        if (decision.mode() != ImportMode.APPLY) throw new IllegalArgumentException("apply requires APPLY mode");
        DryRunState state = dryRuns.get(decision.importId());
        if (state == null) throw new DataStoreException("RTS-DATA-006", "rts.core.migrate.dryRunRequired");
        if (!decision.confirm() || decision.dryRunDigest() == null || !decision.dryRunDigest().equals(state.digest)) {
            throw new DataStoreException("RTS-DATA-006", "rts.core.migrate.digestOrConfirmRequired");
        }
        if (!Objects.equals(decision.targetScope(), ScopeKey.of(state.target).value())
                || decision.onConflict() != state.onConflict || !decision.kinds().equals(state.kinds)) {
            throw new DataStoreException("RTS-DATA-006", "rts.core.migrate.decisionMismatch");
        }
        if (!state.report.applyAllowed()) throw new DataStoreException("RTS-DATA-006", "rts.core.migrate.applyNotAllowed");
        List<FileSnapshot> now = scanner.scan(state.root).files();
        if (!now.equals(state.snapshots)) throw new DataStoreException("RTS-DATA-009", "rts.core.migrate.sourceChanged");
        try {
            backups.backupSources(decision.importId(), state.root, state.snapshots);
        } catch (IOException failure) {
            throw new DataStoreException("RTS-DATA-004", "rts.core.migrate.backupFailed");
        }
        long atMs = Math.max(0L, clock.millis());
        EnumMap<ImportKind, Integer> files = zero();
        EnumMap<ImportKind, Integer> records = zero();
        EnumMap<ImportKind, Integer> accepted = zero();
        EnumMap<ImportKind, Integer> skipped = zero();
        EnumMap<ImportKind, Integer> conflicts = zero();
        EnumMap<ImportKind, Integer> rejected = zero();
        List<ImportConflict> conflictList = new ArrayList<>();
        List<ImportDiagnostic> diagnosticsOut = new ArrayList<>();
        List<ImportSession> sessions = new ArrayList<>();
        boolean failed = false;
        for (ImportKind kind : ImportKind.values()) {
            if (decision.kinds().get(kind) != ImportKindPolicy.IMPORT) continue;
            Optional<Importer> found = registry.find(kind);
            if (found.isEmpty()) {
                failed = true;
                rejected.put(kind, 1);
                diagnosticsOut.add(ImportDiagnostic.error("RTS-DATA-006", "rts.core.migrate.importerMissing", "", kind.name()));
                break;
            }
            files.put(kind, state.snapshots.size());
            ImportSession session = new ImportSession(this, decision.importId(), kind, ImportMode.APPLY, atMs, state.root,
                    state.target, decision.onConflict(), diagnostics);
            sessions.add(session);
            try {
                ImportSummary summary = found.get().apply(session, decision);
                if (summary == null || summary.kind() != kind) throw new IllegalStateException("summary kind mismatch");
                session.addDiagnostics(summary.diagnostics());
                for (ImportConflict conflict : summary.conflicts()) {
                    boolean already = session.conflicts().stream().anyMatch(existing ->
                            existing.sourceKey().equals(conflict.sourceKey()) || existing.targetKey().equals(conflict.targetKey()));
                    if (!already) session.addConflict(conflict);
                }
                records.put(kind, summary.records());
                accepted.put(kind, summary.accepted());
                skipped.put(kind, summary.skipped());
                conflicts.put(kind, Math.max(summary.conflicts().size(), session.conflictCount()));
                rejected.put(kind, Math.max(summary.rejected(), session.rejectedCount()));
                conflictList.addAll(session.conflicts());
                diagnosticsOut.addAll(session.diagnosticsOut());
            } catch (Throwable failure) {
                failed = true;
                rejected.put(kind, rejected.get(kind) + 1);
                diagnosticsOut.add(ImportDiagnostic.error("RTS-DATA-006", "rts.core.migrate.applyFailed",
                        kind.name(), failure.getClass().getSimpleName()));
                session.addDiagnostic(diagnosticsOut.get(diagnosticsOut.size() - 1));
                diagnosticsOut.addAll(session.diagnosticsOut());
                break;
            }
        }
        if (failed) {
            for (int i = sessions.size() - 1; i >= 0; i--) {
                if (!sessions.get(i).rollback()) {
                    diagnosticsOut.add(ImportDiagnostic.error("RTS-DATA-004", "rts.core.migrate.rollbackFailed", "", "rollback"));
                }
            }
            dryRuns.remove(decision.importId());
            return new ImportReport(decision.importId(), atMs, state.report.sources(), files, records, accepted, skipped,
                    conflicts, rejected, conflictList, diagnosticsOut, state.digest, false);
        }
        dryRuns.remove(decision.importId());
        applied.put(decision.importId(), new AppliedState(sessions, state.digest, state.report.sources()));
        return new ImportReport(decision.importId(), atMs, state.report.sources(), files, records, accepted, skipped,
                conflicts, rejected, conflictList, diagnosticsOut, state.digest, true);
    }

    public ImportReport rollback(String importId) {
        AppliedState state = applied.get(importId);
        if (state == null) throw new DataStoreException("RTS-DATA-006", "rts.core.migrate.notApplied");
        List<ImportDiagnostic> diagnosticsOut = new ArrayList<>();
        boolean ok = true;
        for (int i = state.sessions.size() - 1; i >= 0; i--) {
            ImportSession session = state.sessions.get(i);
            if (!session.rollback()) ok = false;
            diagnosticsOut.addAll(session.diagnosticsOut());
        }
        if (ok) applied.remove(importId);
        ImportReport report = new ImportReport(importId, Math.max(0L, clock.millis()), state.sources, zero(), zero(),
                zero(), zero(), zero(), zero(), List.of(), diagnosticsOut, state.digest, ok);
        return report;
    }
    public Optional<ImportReport> lastDryRun(String importId) {
        DryRunState state = dryRuns.get(importId);
        return state == null ? Optional.empty() : Optional.of(state.report);
    }
    private record DryRunState(String digest, ScopeId target, ConflictPolicy onConflict,
            Map<ImportKind, ImportKindPolicy> kinds, Path root, List<FileSnapshot> snapshots, ImportReport report) {}
    private record AppliedState(List<ImportSession> sessions, String digest, List<ImportSource> sources) {}
}
