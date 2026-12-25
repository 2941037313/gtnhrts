package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.automation.production.line.store.LineBindingValidator.Rejection;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.ReadOnlyHandle;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Scoped P009 store for LineBinding records. Persisted schema/revision/checksum stay in P009;
 * in-memory records are collection copies, never live world/station/plan state. Disabled records
 * are retained; deletion is explicit-only and refused while in-flight/unfinished work is reported.
 */
public final class LineBindingStore implements AutoCloseable {
    public static final String KIND = LineStoreCodec.KIND_BINDINGS;
    public static final String NAME = "bindings";
    public static final String NAMESPACE = LineStoreCodec.NS_BINDINGS;
    public static final long MAX_BYTES = 16L * 1024L * 1024L;

    public record Snapshot(ScopeId scope, long revision, List<LineBinding> bindings, LoadState state,
            List<String> issues, String checksum) {
        public Snapshot {
            Objects.requireNonNull(scope, "scope");
            bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
            Objects.requireNonNull(state, "state");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public boolean writable() {
            return state == LoadState.READY;
        }

        public Optional<LineBinding> find(String lineId) {
            return bindings.stream().filter(b -> b.lineId().equals(lineId)).findFirst();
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

    public LineBindingStore(DataStore dataStore, ScopeId scope, DiagnosticSink sink) {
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
        return new KindSpec(KIND, EnumSet.allOf(ScopeKind.class), false,
                com.gtnhrts.rts.core.store.FailurePolicy.QUARANTINE, "automation", false, MAX_BYTES, 2);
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

    public synchronized List<LineBinding> all() {
        return document.bindings();
    }

    public synchronized Optional<LineBinding> binding(String lineId) {
        if (lineId == null) return Optional.empty();
        return document.bindings().stream().filter(b -> b.lineId().equals(lineId)).findFirst();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(scope, document.revision(), document.bindings(), state, loadIssues, checksum);
    }

    public synchronized Snapshot snapshot(ScopeId requested) {
        if (!scope.equals(Objects.requireNonNull(requested, "requested"))) {
            throw new IllegalArgumentException("snapshot scope does not match store scope");
        }
        return snapshot();
    }

    /** P009 read/migrate only; original corrupt/future files are never overwritten. */
    public synchronized LineBindingStore reload() {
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
        LineBindingValidator.Accepted<LineBinding> accepted = LineBindingValidator.validateBindings(raw.bindings());
        List<String> issues = new ArrayList<>(raw.issues());
        for (String issue : raw.issues()) {
            emit("bad-row", Severity.WARN, "load", Map.of("issue", issue));
        }
        for (Rejection rejection : accepted.rejected()) {
            issues.add(rejection.reason() + ":" + rejection.detail());
            emit("bad-row", Severity.WARN, "load", rejectionFields(rejection));
        }
        document = Document.current(raw.revision(), accepted.accepted(), List.of(), List.of());
        checksum = rawChecksum;
        loadIssues = List.copyOf(issues);
        loadRejections = accepted.rejected();
        state = LoadState.READY;
    }

    /** Probe with the legacy envelope version through P009's non-mutating import handle. */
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

    public synchronized Optional<Rejection> upsertBinding(LineBinding binding) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        Optional<Rejection> invalid = LineBindingValidator.validateBinding(binding);
        if (invalid.isPresent()) return invalid;
        List<LineBinding> rows = new ArrayList<>(document.bindings());
        int existing = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).lineId().equals(binding.lineId())) {
                existing = i;
                break;
            }
        }
        if (existing >= 0) {
            LineBinding old = rows.get(existing);
            if (old.equals(binding)) return Optional.empty();
            if (binding.version() <= old.version()) {
                return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                        "version_not_increasing", "binding-version-must-increase", binding.machinePos()));
            }
            rows.set(existing, binding);
        } else {
            rows.add(binding);
        }
        Document next = Document.current(document.revision() + 1L, rows, List.of(), List.of());
        return persist(next);
    }

    /** Explicit rebind: next.version must increase and old external-IO baselines are invalidated. */
    public synchronized Optional<Rejection> rebind(LineBinding binding, ExternalIoStore externalIo) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        Optional<Rejection> invalid = LineBindingValidator.validateBinding(binding);
        if (invalid.isPresent()) return invalid;
        if (binding == null || binding(binding.lineId()).isEmpty()) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "binding_not_found", "rebind-requires-existing-binding", binding == null ? null : binding.machinePos()));
        }
        LineBinding old = binding(binding.lineId()).orElseThrow();
        if (binding.version() <= old.version()) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "version_not_increasing", "rebind-requires-new-version", binding.machinePos()));
        }
        if (externalIo == null || externalIo.state() != LoadState.READY || !scope.equals(externalIo.scope())) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "external_store_unavailable", "rebind-requires-ready-same-scope-external-store",
                    binding.machinePos()));
        }
        Optional<Rejection> result = upsertBinding(binding);
        if (result.isPresent()) return result;
        Optional<Rejection> invalidated = externalIo.invalidateForLine(binding.lineId());
        if (invalidated.isPresent()) {
            emit("baseline-invalidation-failed", Severity.ERROR, "rebind",
                    Map.of("lineId", binding.lineId(), "reason", invalidated.get().reason()));
        }
        return invalidated;
    }

    /** Only the enabled bit changes here; record, version, keys and external baselines stay intact. */
    public synchronized Optional<Rejection> setEnabled(String lineId, boolean enabled) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        Optional<LineBinding> found = binding(lineId);
        if (found.isEmpty()) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "binding_not_found", "set-enabled-not-found", null));
        }
        LineBinding old = found.get();
        if (old.enabled() == enabled) return Optional.empty();
        LineBinding changed = new LineBinding(old.lineId(), old.name(), old.mode(), enabled, old.dimension(),
                old.machinePos(), old.inPort(), old.outPort(), old.recipeRef(), old.passiveOutputKeys(),
                old.version());
        List<LineBinding> rows = new ArrayList<>(document.bindings());
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).lineId().equals(lineId)) {
                rows.set(i, changed);
                break;
            }
        }
        Document next = Document.current(document.revision() + 1L, rows, List.of(), List.of());
        Optional<Rejection> result = persist(next);
        if (result.isEmpty() && enabled) {
            // No confirmation is stored here: re-enable requires a fresh live recovery check.
            emit("confirmation-required", Severity.INFO, "enable", Map.of("lineId", lineId));
        }
        return result;
    }

    public synchronized Optional<Rejection> removeBinding(String lineId, boolean explicitPlayerConfirmed,
            boolean hasInFlightOrUnfinished) {
        Optional<Rejection> blocked = requireWritable();
        if (blocked.isPresent()) return blocked;
        if (!explicitPlayerConfirmed) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "explicit_confirmation_required", "delete-requires-explicit-player-confirmation", null));
        }
        if (hasInFlightOrUnfinished) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_IN_FLIGHT,
                    "in_flight_or_unfinished", "drain-and-clear-work-before-delete", null));
        }
        Optional<LineBinding> found = binding(lineId);
        if (found.isEmpty()) {
            return Optional.of(LineBindingValidator.rejection(LineBindingValidator.CODE_GENERAL,
                    "binding_not_found", "delete-not-found", null));
        }
        List<LineBinding> rows = new ArrayList<>(document.bindings());
        rows.removeIf(b -> b.lineId().equals(lineId));
        Document next = Document.current(document.revision() + 1L, rows, List.of(), List.of());
        return persist(next);
    }

    private Map<String, String> rejectionFields(Rejection rejection) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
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
