package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.plan.PassiveLine;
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
 * Scoped store for read-only PassiveLine records. predictable is always false; outputKeys are
 * copied verbatim and never interpreted as available stock, supply or an executable batch.
 */
public final class PassiveLineStore implements AutoCloseable {
    public static final String KIND = LineStoreCodec.KIND_PASSIVE;
    public static final String NAME = "passive";
    public static final String NAMESPACE = LineStoreCodec.NS_PASSIVE;
    public static final long MAX_BYTES = 16L * 1024L * 1024L;

    public record Snapshot(ScopeId scope, long revision, List<PassiveLine> passive, LoadState state,
            List<String> issues, String checksum) {
        public Snapshot {
            Objects.requireNonNull(scope, "scope");
            passive = List.copyOf(Objects.requireNonNull(passive, "passive"));
            Objects.requireNonNull(state, "state");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public boolean writable() {
            return state == LoadState.READY;
        }

        public boolean supplyOrInventory() {
            return false;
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

    public PassiveLineStore(DataStore dataStore, ScopeId scope, DiagnosticSink sink) {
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

    public synchronized List<PassiveLine> all() {
        return document.passive();
    }

    public synchronized Optional<PassiveLine> passive(String lineId) {
        if (lineId == null) return Optional.empty();
        return document.passive().stream().filter(p -> p.lineId().equals(lineId)).findFirst();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(scope, document.revision(), document.passive(), state, loadIssues, checksum);
    }

    public synchronized Snapshot snapshot(ScopeId requested) {
        if (!scope.equals(Objects.requireNonNull(requested, "requested"))) {
            throw new IllegalArgumentException("snapshot scope does not match store scope");
        }
        return snapshot();
    }

    public synchronized PassiveLineStore reload() {
        Optional<Document> legacy = probeLegacy();
        if (legacy.isPresent()) {
            migrateLegacyDocument(legacy.get());
            return this;
        }
        try {
            Optional<Document> loaded = handle.load();
            if (loaded.isEmpty()) {
                document = Document.empty();
                checksum = null;
                loadIssues = List.of();
                loadRejections = List.of();
                state = LoadState.READY;
                return this;
            }
            Document raw = loaded.get();
            String rawChecksum = LineStoreCodec.checksumOf(raw, key.kind(), ScopeKey.of(scope).value());
            installCurrent(raw, rawChecksum);
            return this;
        } catch (DataStoreException failure) {
            if ("RTS-DATA-007".equals(failure.code())) {
                becomeReadOnly("migration-rejected", Map.of("problems", "legacy-payload-unreadable"));
                return this;
            }
            if ("RTS-DATA-002".equals(failure.code())) {
                becomeReadOnly("future-schema", Map.of("underlyingCode", failure.code()));
                return this;
            }
            becomeReadOnly("bad-store-file", Map.of("underlyingCode", failure.code()));
            return this;
        } catch (RuntimeException failure) {
            becomeReadOnly("load-failed", Map.of("failure", failure.getClass().getSimpleName()));
            return this;
        }
    }

    private void installCurrent(Document raw, String rawChecksum) {
        LineBindingValidator.Accepted<PassiveLine> accepted = LineBindingValidator.validatePassives(raw.passive());
        List<String> issues = new ArrayList<>(raw.issues());
        for (String issue : raw.issues()) {
            emit("bad-row", Severity.WARN, "load", Map.of("issue", issue));
        }
        for (Rejection rejection : accepted.rejected()) {
            issues.add(rejection.reason() + ":" + rejection.detail());
            emit("bad-row", Severity.WARN, "load", rejectionFields(rejection));
        }
        document = Document.current(raw.revision(), List.of(), List.of(), accepted.accepted());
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
                reload();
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

    public synchronized Optional<Rejection> upsert(PassiveLine line) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        Optional<Rejection> invalid = LineBindingValidator.validatePassive(line);
        if (invalid.isPresent()) return invalid;
        List<PassiveLine> rows = new ArrayList<>(document.passive());
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).lineId().equals(line.lineId())) {
                if (rows.get(i).equals(line)) return Optional.empty();
                rows.set(i, line);
                return persist(Document.current(document.revision() + 1L, List.of(), List.of(), rows));
            }
        }
        rows.add(line);
        return persist(Document.current(document.revision() + 1L, List.of(), List.of(), rows));
    }

    /** Passive records may be removed only explicitly; predictable remains false by C05. */
    public synchronized Optional<Rejection> remove(String lineId, boolean explicitPlayerConfirmed) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        if (!explicitPlayerConfirmed) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "explicit_confirmation_required", "delete-requires-explicit-player-confirmation", null));
        }
        List<PassiveLine> rows = new ArrayList<>(document.passive());
        if (!rows.removeIf(p -> p.lineId().equals(lineId))) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "passive_line_not_found", "delete-not-found", null));
        }
        return persist(Document.current(document.revision() + 1L, List.of(), List.of(), rows));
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
