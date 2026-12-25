package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.automation.production.line.store.LineBindingValidator.Rejection;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import com.gtnhrts.rts.core.store.FailurePolicy;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import com.gtnhrts.rts.core.store.ReadOnlyHandle;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Scoped store for ExternalIoBinding rows. Baselines/observedAt are saved verbatim for P070; this
 * store never samples containers, computes deltas or judges output fullness.
 */
public final class ExternalIoStore implements AutoCloseable {
    public static final String KIND = LineStoreCodec.KIND_EXTERNAL_IO;
    public static final String NAME = "external-io";
    public static final String NAMESPACE = LineStoreCodec.NS_EXTERNAL_IO;
    public static final long MAX_BYTES = 16L * 1024L * 1024L;

    public record Baseline(Map<String, Integer> counts, long observedAt) {
        public Baseline {
            counts = Map.copyOf(Objects.requireNonNull(counts, "counts"));
        }
    }

    public record Snapshot(ScopeId scope, long revision, List<ExternalIoBinding> externalIo, LoadState state,
            List<String> issues, String checksum) {
        public Snapshot {
            Objects.requireNonNull(scope, "scope");
            externalIo = List.copyOf(Objects.requireNonNull(externalIo, "externalIo"));
            Objects.requireNonNull(state, "state");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public boolean writable() {
            return state == LoadState.READY;
        }
    }

    private final DataStore dataStore;
    private final ScopeId scope;
    private final DataKey key;
    private final DiagnosticSink sink;
    private final StoreHandle<Document> handle;
    private final AtomicLong diagnosticsSeq = new AtomicLong();
    private LoadState state = LoadState.UNLOADED;
    private Document document = Document.empty();
    private String checksum;
    private List<String> loadIssues = List.of();
    private List<Rejection> loadRejections = List.of();

    public ExternalIoStore(DataStore dataStore, ScopeId scope, DiagnosticSink sink) {
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.key = key(scope);
        this.handle = dataStore.handle(key, new LineStoreCodec());
        reload();
    }

    public static DataKey key(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return new DataKey(scope, DataKey.NO_DIMENSION, KIND, NAME);
    }

    public static KindSpec kindSpec() {
        return new KindSpec(KIND, EnumSet.allOf(ScopeKind.class), false, FailurePolicy.QUARANTINE,
                "automation", false, MAX_BYTES, 2);
    }

    public static void registerKind(KindRegistry registry) {
        Objects.requireNonNull(registry, "registry").register(kindSpec());
    }

    public ScopeId scope() {
        return scope;
    }

    public DataKey key() {
        return key;
    }

    public DataStore dataStore() {
        return dataStore;
    }

    public synchronized LoadState state() {
        return state;
    }

    public synchronized String checksum() {
        return checksum;
    }

    public synchronized List<String> loadIssues() {
        return loadIssues;
    }

    public synchronized List<Rejection> loadRejections() {
        return loadRejections;
    }

    public synchronized List<ExternalIoBinding> all() {
        return document.externalIo();
    }

    public synchronized Optional<ExternalIoBinding> external(String bindingId) {
        if (bindingId == null) return Optional.empty();
        return document.externalIo().stream().filter(b -> b.bindingId().equals(bindingId)).findFirst();
    }

    public synchronized List<ExternalIoBinding> externalForLine(String lineId) {
        if (lineId == null) return List.of();
        return document.externalIo().stream().filter(b -> b.lineId().equals(lineId)).toList();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(scope, document.revision(), document.externalIo(), state, loadIssues, checksum);
    }

    public synchronized Snapshot snapshot(ScopeId requested) {
        if (!scope.equals(Objects.requireNonNull(requested, "requested"))) {
            throw new IllegalArgumentException("snapshot scope does not match store scope");
        }
        return snapshot();
    }

    public synchronized ExternalIoStore reload() {
        reloadInternal();
        return this;
    }

    private void reloadInternal() {
        Optional<Document> legacy = probeLegacy();
        if (legacy.isPresent()) {
            migrateLegacyDocument(legacy.get());
            return;
        }
        try {
            Optional<Document> loaded = handle.load();
            if (loaded.isEmpty()) {
                document = Document.empty();
                checksum = null;
                loadIssues = List.of();
                loadRejections = List.of();
                state = LoadState.READY;
                return;
            }
            Document raw = loaded.get();
            String rawChecksum = LineStoreCodec.checksumOf(raw, key.kind(), ScopeKey.of(scope).value());
            installCurrent(raw, rawChecksum);
        } catch (DataStoreException failure) {
            if ("RTS-DATA-007".equals(failure.code())) {
                becomeReadOnly("migration-rejected", Map.of("problems", "legacy-payload-unreadable"));
                return;
            }
            if ("RTS-DATA-002".equals(failure.code())) {
                becomeReadOnly("future-schema", Map.of("underlyingCode", failure.code()));
                return;
            }
            becomeReadOnly("bad-store-file", Map.of("underlyingCode", failure.code()));
        } catch (RuntimeException failure) {
            becomeReadOnly("load-failed", Map.of("failure", failure.getClass().getSimpleName()));
        }
    }

    private void installCurrent(Document raw, String rawChecksum) {
        LineBindingValidator.Accepted<ExternalIoBinding> accepted =
                LineBindingValidator.validateExternalShapes(raw.externalIo());
        List<String> issues = new ArrayList<>(raw.issues());
        for (String issue : raw.issues()) {
            emit("bad-row", Severity.WARN, "load", Map.of("issue", issue));
        }
        for (Rejection rejection : accepted.rejected()) {
            issues.add(rejection.reason() + ":" + rejection.detail());
            emit("bad-row", Severity.WARN, "load", rejectionFields(rejection));
        }
        document = Document.current(raw.revision(), List.of(), accepted.accepted(), List.of());
        checksum = rawChecksum;
        loadIssues = List.copyOf(issues);
        loadRejections = accepted.rejected();
        state = LoadState.READY;
    }

    private Optional<Document> probeLegacy() {
        try (ReadOnlyHandle<Document> legacyHandle = dataStore.importReadOnly(key, LineStoreCodec.legacy())) {
            return legacyHandle.load();
        } catch (RuntimeException notLegacyOrUnreadable) {
            return Optional.empty();
        }
    }

    private void migrateLegacyDocument(Document legacy) {
        String legacyChecksum = LineStoreCodec.checksumOf(legacy, key.kind(), ScopeKey.of(scope).value());
        LineStoreMigrator.Result migration = LineStoreMigrator.migrate(key.kind(), legacy);
        if (!migration.accepted()) {
            becomeReadOnly("migration-rejected", Map.of("problems", String.join("|", migration.problems())));
            return;
        }
        StoreHandle<Document> migrationHandle = dataStore.handle(key, LineStoreCodec.migrationWriteCodec());
        try {
            String nextChecksum = migrationHandle.save(migration.document(), legacyChecksum);
            if (nextChecksum == null) {
                becomeReadOnly("migration-write-failed", Map.of());
                return;
            }
            installCurrent(migration.document(), nextChecksum);
            emit("migrated", Severity.INFO, "migrate", Map.of("fromSchema", "1", "toSchema", "2"));
        } catch (DataStoreException failure) {
            becomeReadOnly("migration-write-failed", Map.of("underlyingCode", failure.code()));
        } catch (RuntimeException failure) {
            becomeReadOnly("migration-write-failed", Map.of("failure", failure.getClass().getSimpleName()));
        } finally {
            migrationHandle.close();
        }
    }

    private void becomeReadOnly(String reason, Map<String, String> fields) {
        document = Document.empty();
        checksum = null;
        loadIssues = List.of(reason);
        loadRejections = List.of();
        state = LoadState.READ_ONLY;
        emit(reason, Severity.WARN, "load", fields);
    }

    private Optional<Rejection> requireWritable() {
        if (state == LoadState.READY) return Optional.empty();
        emit("read-only", Severity.WARN, "write", Map.of("state", state.name()));
        return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL, "store_read_only",
                "store-state-" + state.name().toLowerCase(), null));
    }

    private Optional<Rejection> persist(Document next) {
        try {
            String nextChecksum = handle.save(next, checksum);
            if (nextChecksum == null) {
                state = LoadState.READ_ONLY;
                emit("write-failed", Severity.ERROR, "save", Map.of());
                return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                        "store_write_failed", "null-checksum", null));
            }
            document = next;
            checksum = nextChecksum;
            state = LoadState.READY;
            return Optional.empty();
        } catch (DataStoreException failure) {
            emit("write-failed", Severity.ERROR, "save", Map.of("underlyingCode", failure.code()));
            if ("RTS-DATA-005".equals(failure.code())) {
                reloadInternal();
                return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                        "stale_revision", "concurrent-write", null));
            }
            state = LoadState.READ_ONLY;
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "store_write_failed", "underlying-" + failure.code().toLowerCase(), null));
        } catch (RuntimeException failure) {
            state = LoadState.READ_ONLY;
            emit("write-failed", Severity.ERROR, "save", Map.of("failure", failure.getClass().getSimpleName()));
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "store_write_failed", "write-exception", null));
        }
    }

    /** P070 writes a baseline/observedAt snapshot verbatim; validation is against a live binding. */
    public synchronized Optional<Rejection> upsert(ExternalIoBinding candidate, LineBinding liveBinding) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        Optional<Rejection> invalid = LineBindingValidator.validateExternal(candidate, liveBinding);
        if (invalid.isPresent()) return invalid;
        List<ExternalIoBinding> rows = new ArrayList<>(document.externalIo());
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).bindingId().equals(candidate.bindingId())) {
                if (rows.get(i).equals(candidate)) return Optional.empty();
                rows.set(i, candidate);
                return persist(Document.current(document.revision() + 1L, List.of(), rows, List.of()));
            }
        }
        rows.add(candidate);
        return persist(Document.current(document.revision() + 1L, List.of(), rows, List.of()));
    }

    public synchronized Optional<Rejection> updateBaseline(String bindingId, Map<String, Integer> baseline,
            long observedAt, LineBinding liveBinding) {
        Optional<ExternalIoBinding> found = external(bindingId);
        if (found.isEmpty()) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "external_binding_not_found", "baseline-binding-not-found", null));
        }
        ExternalIoBinding old = found.get();
        try {
            ExternalIoBinding changed = new ExternalIoBinding(old.bindingId(), old.lineId(), old.role(),
                    old.portPos(), baseline, observedAt);
            return upsert(changed, liveBinding);
        } catch (RuntimeException invalid) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "invalid_external_io", "baseline-or-observed-at-invalid", old.portPos()));
        }
    }

    public synchronized Optional<Baseline> baseline(String bindingId) {
        return external(bindingId).map(b -> new Baseline(b.baseline(), b.observedAt()));
    }

    /** Explicit rebind invalidation: old baselines cannot be used for a newly bound line version. */
    public synchronized Optional<Rejection> invalidateForLine(String lineId) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        List<ExternalIoBinding> rows = new ArrayList<>(document.externalIo());
        boolean changed = false;
        for (int i = 0; i < rows.size(); i++) {
            ExternalIoBinding old = rows.get(i);
            if (!old.lineId().equals(lineId)) continue;
            if (old.baseline().isEmpty() && old.observedAt() == 0L) continue;
            rows.set(i, new ExternalIoBinding(old.bindingId(), old.lineId(), old.role(), old.portPos(), Map.of(), 0L));
            changed = true;
        }
        if (!changed) return Optional.empty();
        return persist(Document.current(document.revision() + 1L, List.of(), rows, List.of()));
    }

    public synchronized Optional<Rejection> removeExternal(String bindingId, boolean explicitPlayerConfirmed) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        if (!explicitPlayerConfirmed) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "explicit_confirmation_required", "delete-requires-explicit-player-confirmation", null));
        }
        List<ExternalIoBinding> rows = new ArrayList<>(document.externalIo());
        boolean removed = rows.removeIf(b -> b.bindingId().equals(bindingId));
        if (!removed) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "external_binding_not_found", "delete-not-found", null));
        }
        return persist(Document.current(document.revision() + 1L, List.of(), rows, List.of()));
    }

    private Map<String, String> rejectionFields(Rejection rejection) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("reason", rejection.reason());
        fields.put("detail", rejection.detail());
        if (rejection.code() != null) fields.put("code", rejection.code());
        if (rejection.at() != null) fields.put("at", rejection.at().x() + "," + rejection.at().y() + ","
                + rejection.at().z());
        return fields;
    }

    private void emit(String token, Severity severity, String operation, Map<String, String> fields) {
        sink.emit(new DiagnosticEvent(diagnosticsSeq.incrementAndGet(), 0L, "automation.production.line.store",
                "rts.automation.production.line.store." + token, severity, operation, "line-store", fields, null, null));
    }

    @Override
    public synchronized void close() {
        handle.close();
    }
}
