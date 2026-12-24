package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.StoreHandle;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.model.TaskRuleException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Production task-store adapter over P009. Checksums are derived from the canonical
 * payload via P009's public EnvelopeCodec because StoreHandle.load() returns only the
 * decoded document; no P009 files or private state are touched.
 */
public final class DataStoreTaskStore implements TaskStorePort {

    public static final String KIND = "tasks";
    public static final String NAME = "tasks";

    private final DataStore store;
    private final ScopeId scope;
    private final TaskDocumentCodec codec = new TaskDocumentCodec();
    private final DataKey key;
    private final StoreHandle<TaskDocument> handle;

    public DataStoreTaskStore(DataStore store, ScopeId scope) {
        this.store = Objects.requireNonNull(store, "store");
        this.scope = Objects.requireNonNull(scope, "scope");
        if (scope.kind() != ScopeKind.PLAYER) {
            throw new IllegalArgumentException("tasks require a PLAYER scope");
        }
        this.key = new DataKey(scope, DataKey.NO_DIMENSION, KIND, NAME);
        this.handle = this.store.handle(key, codec);
    }

    public DataKey key() {
        return key;
    }

    @Override
    public Optional<StoredTasks> load() {
        try {
            Optional<TaskDocument> loaded = handle.load();
            if (loaded.isEmpty()) {
                return Optional.empty();
            }
            TaskDocument doc = Objects.requireNonNull(loaded.get(), "loaded task document");
            return Optional.of(new StoredTasks(doc, checksumOf(doc)));
        } catch (DataStoreException failure) {
            throw map(failure);
        }
    }

    @Override
    public String save(TaskDocument document, String expectedChecksum) {
        Objects.requireNonNull(document, "document");
        try {
            String checksum = handle.save(document, expectedChecksum);
            if (checksum == null || checksum.isEmpty()) {
                throw new IllegalStateException("P009 save returned no checksum");
            }
            return checksum;
        } catch (DataStoreException failure) {
            throw map(failure);
        }
    }

    private String checksumOf(TaskDocument document) {
        String scopeText = ScopeKey.of(scope).value();
        byte[] encoded = EnvelopeCodec.encode(codec, KIND, scopeText, document,
                "1970-01-01T00:00:00Z");
        return EnvelopeCodec.decode(encoded, codec, KIND, scopeText).checksum();
    }

    private static TaskRuleException map(DataStoreException failure) {
        return new TaskRuleException("RTS-CORE-016", "rts.core.task.persist-failed",
                Map.of("data.code", failure.code()), null, 0L);
    }
}
