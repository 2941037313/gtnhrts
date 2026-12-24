package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.migrate.ConflictPolicy;
import com.gtnhrts.rts.api.migrate.ImportConflict;
import com.gtnhrts.rts.api.migrate.ImportContext;
import com.gtnhrts.rts.api.migrate.ImportDiagnostic;
import com.gtnhrts.rts.api.migrate.ImportKind;
import com.gtnhrts.rts.api.migrate.ImportMode;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** One importer run bound to a real P009 DataStore; tracks only keys newly created for safe rollback. */
public final class ImportSession implements ImportContext {
    private final ImportFramework framework;
    private final String importId;
    private final ImportKind kind;
    private final ImportMode mode;
    private final long atMs;
    private final Path sourceRoot;
    private final ScopeId targetScope;
    private final ConflictPolicy conflictPolicy;
    private final DiagnosticSink diagnostics;
    private final List<ImportDiagnostic> diagnosticsOut = new ArrayList<>();
    private final List<ImportConflict> conflicts = new ArrayList<>();
    private final Map<DataKey, String> writtenChecksums = new LinkedHashMap<>();
    private final Map<DataKey, Codec<?>> writtenCodecs = new LinkedHashMap<>();
    private final List<List<ImportDiagnostic>> conflictDiagnostics = new ArrayList<>();
    private int reportedRecords;
    private int reportedAccepted;
    private int reportedSkipped;
    private int reportedConflicts;
    private int reportedRejected;
    private int written;
    private int skipped;
    private int conflictWrites;

    ImportSession(ImportFramework framework, String importId, ImportKind kind, ImportMode mode, long atMs,
            Path sourceRoot, ScopeId targetScope, ConflictPolicy conflictPolicy, DiagnosticSink diagnostics) {
        this.framework = framework;
        this.importId = importId;
        this.kind = kind;
        this.mode = mode;
        this.atMs = atMs;
        this.sourceRoot = sourceRoot;
        this.targetScope = targetScope;
        this.conflictPolicy = conflictPolicy;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override public String importId() { return importId; }
    @Override public ImportKind kind() { return kind; }
    @Override public ImportMode mode() { return mode; }
    @Override public long atMs() { return atMs; }
    @Override public Path sourceRoot() { return sourceRoot; }
    @Override public String targetScope() { return framework.scopeKey(targetScope); }
    @Override public ScopeId targetScopeId() { return targetScope; }
    @Override public ConflictPolicy onConflict() { return conflictPolicy; }
    @Override public DiagnosticSink diagnostics() { return diagnostics; }

    @Override
    public <T> Optional<T> read(DataKey key, Codec<T> codec) {
        requireTarget(key);
        Objects.requireNonNull(codec, "codec");
        return framework.dataStore().handle(key, codec).load();
    }

    private void requireTarget(DataKey key) {
        Objects.requireNonNull(key, "key");
        if (!targetScope.equals(key.scope())) {
            throw new IllegalArgumentException("write/read outside explicit target scope is refused");
        }
    }

    @Override
    public synchronized <T> WriteResult put(DataKey key, Codec<T> codec, T value) {
        requireTarget(key);
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(value, "value");
        if (mode != ImportMode.APPLY) throw new IllegalStateException("writes are only permitted in APPLY");
        StoreHandle<T> existing = framework.dataStore().handle(key, codec);
        Optional<T> current;
        try {
            current = existing.load();
        } catch (DataStoreException failure) {
            diagnosticsOut.add(ImportDiagnostic.error(failure.code(), "rts.core.migrate.targetUnreadable",
                    key.kind() + "/" + key.name(), failure.code()));
            reportedRejected++;
            throw failure;
        }
        if (current.isPresent()) {
            boolean identical = Objects.equals(current.get(), value);
            String reason = identical ? "target-exists-identical" : "target-exists-different";
            conflicts.add(new ImportConflict(kind, key.name(), targetString(key), reason, List.of("SKIP", "KEEP_BOTH")));
            reportedConflicts++;
            if (identical || conflictPolicy == ConflictPolicy.SKIP) {
                skipped++;
                return new WriteResult(key, null, false, true);
            }
            DataKey candidate = nextFreeName(key, codec);
            StoreHandle<T> handle = framework.dataStore().handle(candidate, codec);
            String checksum;
            try {
                checksum = handle.save(value, null);
            } catch (DataStoreException failure) {
                diagnosticsOut.add(ImportDiagnostic.error(failure.code(), "rts.core.migrate.writeFailed",
                        candidate.kind() + "/" + candidate.name(), failure.code()));
                reportedRejected++;
                throw failure;
            }
            remember(candidate, checksum, codec);
            conflictWrites++;
            return new WriteResult(candidate, checksum, true, true);
        }
        String checksum;
        try {
            checksum = existing.save(value, null);
        } catch (DataStoreException failure) {
            diagnosticsOut.add(ImportDiagnostic.error(failure.code(), "rts.core.migrate.writeFailed",
                    key.kind() + "/" + key.name(), failure.code()));
            reportedRejected++;
            throw failure;
        }
        remember(key, checksum, codec);
        return new WriteResult(key, checksum, true, false);
    }

    private <T> DataKey nextFreeName(DataKey base, Codec<T> codec) {
        for (int suffix = 2; suffix < 10_000; suffix++) {
            String tail = "-" + suffix;
            String name = base.name();
            if (name.length() + tail.length() > 64) name = name.substring(0, 64 - tail.length());
            DataKey candidate = new DataKey(base.scope(), base.dimension(), base.kind(), name + tail);
            if (framework.dataStore().handle(candidate, codec).load().isEmpty()) return candidate;
        }
        throw new DataStoreException("RTS-DATA-003", "rts.core.migrate.tooManyConflicts");
    }

    private void remember(DataKey key, String checksum, Codec<?> codec) {
        writtenChecksums.put(key, checksum);
        writtenCodecs.put(key, codec);
        written++;
    }

    private static String targetString(DataKey key) {
        return key.kind() + "/" + key.name();
    }

    @Override
    public synchronized void reportCounts(int records, int accepted, int skipped, int conflicts, int rejected) {
        if (records < 0 || accepted < 0 || skipped < 0 || conflicts < 0 || rejected < 0) {
            throw new IllegalArgumentException("negative counts");
        }
        reportedRecords = records;
        reportedAccepted = accepted;
        reportedSkipped = skipped;
        reportedConflicts = conflicts;
        reportedRejected = rejected;
    }

    void addDiagnostics(List<ImportDiagnostic> values) {
        if (values != null) for (ImportDiagnostic value : values) if (value != null) diagnosticsOut.add(value);
    }

    void addDiagnostic(ImportDiagnostic value) { if (value != null) diagnosticsOut.add(value); }
    void addConflict(ImportConflict value) { if (value != null) conflicts.add(value); }
    int writtenCount() { return written; }
    int conflictCount() { return reportedConflicts > 0 ? reportedConflicts : conflicts.size(); }
    int skippedCount() { return reportedSkipped > 0 ? reportedSkipped : skipped; }
    int rejectedCount() { return reportedRejected; }
    int reportedAcceptedForDryRun() { return reportedAccepted > 0 ? reportedAccepted : written + conflictWrites; }
    int recordsCount() { return reportedRecords > 0 ? reportedRecords : written + conflictWrites + skipped + reportedRejected; }
    List<ImportDiagnostic> diagnosticsOut() { return List.copyOf(diagnosticsOut); }
    List<ImportConflict> conflicts() { return List.copyOf(conflicts); }
    Map<DataKey, String> writtenChecksums() { return Collections.unmodifiableMap(new LinkedHashMap<>(writtenChecksums)); }

    /** Deletes only keys created by this session; pre-existing targets are never touched. */
    public synchronized boolean rollback() {
        boolean ok = true;
        List<DataKey> keys = new ArrayList<>(writtenChecksums.keySet());
        Collections.reverse(keys);
        for (DataKey key : keys) {
            String expected = writtenChecksums.get(key);
            @SuppressWarnings("unchecked")
            Codec<Object> codec = (Codec<Object>) writtenCodecs.get(key);
            try {
                framework.dataStore().handle(key, codec).delete(expected);
                writtenChecksums.remove(key);
                writtenCodecs.remove(key);
            } catch (RuntimeException failure) {
                ok = false;
                diagnosticsOut.add(ImportDiagnostic.error("RTS-DATA-004", "rts.core.migrate.rollbackFailed",
                        targetString(key), failure.getClass().getSimpleName()));
            }
        }
        return ok;
    }
}
