package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.autocore.production.queue.QueuePersistenceModel;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.RecoveryResult;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Thin P009 adapter for the single world-scoped queue.v1 payload; no hand-written file IO. */
public final class QueueStore {

    private static final String KIND = "queue";
    private static final String NAME = "queue";

    public record Record(QueuePersistenceModel.Stored stored, String checksum) {
        public Record {
            Objects.requireNonNull(stored, "stored");
            if (checksum == null || checksum.isBlank()) {
                throw new IllegalArgumentException("checksum required");
            }
        }
    }

    public record LoadOutcome(Record record, boolean corrupt, boolean unavailable,
            boolean unsupported, String dataCode, String reason) {
        public LoadOutcome {
            if (corrupt && unavailable) {
                throw new IllegalArgumentException("corrupt and unavailable are mutually exclusive");
            }
        }
    }

    public static final class QueueStoreException extends RuntimeException {
        private final String dataCode;
        private final String reason;

        public QueueStoreException(String dataCode, String reason) {
            super((dataCode == null ? "RTS-EXEC-025" : dataCode) + " " + reason);
            this.dataCode = dataCode;
            this.reason = reason;
        }

        public String dataCode() {
            return dataCode;
        }

        public String reason() {
            return reason;
        }
    }

    private final DataStore dataStore;

    public QueueStore(DataStore dataStore) {
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
    }

    public static boolean supports(ScopeId scope) {
        return scope != null && (scope.kind() == ScopeKind.SOLO
                || scope.kind() == ScopeKind.MULTIPLAYER);
    }

    public static DataKey keyFor(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return new DataKey(scope, DataKey.NO_DIMENSION, KIND, NAME);
    }

    public LoadOutcome load(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        if (!supports(scope)) {
            return new LoadOutcome(null, false, false, true, "RTS-EXEC-030", "unsupported_scope");
        }
        StoreHandle<QueuePersistenceModel.Stored> handle = dataStore.handle(keyFor(scope),
                new QueueCodec(scope));
        try {
            Optional<QueuePersistenceModel.Stored> loaded = handle.load();
            if (loaded.isEmpty()) {
                return new LoadOutcome(null, false, false, false, null, "missing");
            }
            Optional<String> checksum = handle.currentChecksum();
            if (checksum == null || checksum.isEmpty() || checksum.get().isBlank()) {
                return new LoadOutcome(null, false, true, false, "RTS-DATA-001",
                        "missing_current_checksum");
            }
            return new LoadOutcome(new Record(loaded.get(), checksum.get()), false, false, false,
                    null, "loaded");
        } catch (DataStoreException failure) {
            String code = failure.code();
            if ("RTS-DATA-001".equals(code) || "RTS-DATA-002".equals(code)
                    || "RTS-DATA-003".equals(code) || "RTS-DATA-007".equals(code)
                    || "RTS-DATA-006".equals(code)) {
                return new LoadOutcome(null, true, false, false, code, "corrupt_queue_file");
            }
            if ("RTS-DATA-010".equals(code)) {
                return new LoadOutcome(null, false, false, true, "RTS-EXEC-030",
                        "unsupported_scope");
            }
            return new LoadOutcome(null, false, true, false, code, "store_unavailable");
        } finally {
            handle.close();
        }
    }

    /** Expected checksum is the P009 currentChecksum value; null only creates a missing file. */
    public String save(ScopeId scope, ProductionQueue queue, String expectedChecksum) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(queue, "queue");
        if (!supports(scope)) {
            throw new QueueStoreException("RTS-EXEC-030", "unsupported_scope");
        }
        StoreHandle<QueuePersistenceModel.Stored> handle = dataStore.handle(keyFor(scope),
                new QueueCodec(scope));
        try {
            String checksum = handle.save(new QueuePersistenceModel.Stored(queue, List.of()),
                    expectedChecksum);
            if (checksum == null || checksum.isBlank()) {
                throw new QueueStoreException("RTS-DATA-001", "missing_saved_checksum");
            }
            return checksum;
        } catch (DataStoreException failure) {
            throw new QueueStoreException(failure.code(), "queue_save_failed");
        } finally {
            handle.close();
        }
    }

    /**
     * Only called after a corrupt QUARANTINE load. P009 makes the preserved copy and unblocks
     * the key; the caller's next save must use expectedChecksum null.
     */
    public void recoverCorrupt(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        if (!supports(scope)) {
            throw new QueueStoreException("RTS-EXEC-030", "unsupported_scope");
        }
        RecoveryResult result = dataStore.recover(keyFor(scope), RecoveryAction.ABANDON_AND_UNBLOCK,
                null);
        if (result == null || !result.accepted()) {
            throw new QueueStoreException(result == null ? "RTS-DATA-001" : result.code(),
                    "queue_recovery_failed");
        }
    }

    private static final class QueueCodec implements Codec<QueuePersistenceModel.Stored> {
        private final ScopeId scope;

        private QueueCodec(ScopeId scope) {
            this.scope = scope;
        }

        @Override
        public int dataVersion() {
            return 1;
        }

        @Override
        public Json encode(EncodeContext context, QueuePersistenceModel.Stored value) {
            return QueuePersistenceModel.encode(value.queue());
        }

        @Override
        public QueuePersistenceModel.Stored decode(DecodeContext context, Json json) {
            return QueuePersistenceModel.decode(json, scope);
        }
    }
}
