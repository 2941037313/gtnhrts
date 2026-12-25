package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.StoreHandle;
import com.gtnhrts.rts.autocore.policy.PolicyCodec;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-dataset P009 adapter. Quarantine/over-limit/too-new failures become READ_ONLY with an empty
 * default in memory; the underlying handle/file is untouched and all writes are refused.
 */
public final class PolicyStore {
    public enum State {
        UNLOADED,
        LOADING,
        READY,
        READ_ONLY,
        FAILED
    }

    private final DataKey key;
    private final StoreHandle<PolicyRules> handle;
    private final PolicyDiagnostics diagnostics;
    private final DataStore batchStore;
    private State state = State.UNLOADED;
    private PolicyRules rules = PolicyRules.empty();
    private String checksum;
    private String lastCode = "";
    private long loadedAtTick;

    public PolicyStore(DataStore store, DataKey key, DiagnosticSink sink) {
        Objects.requireNonNull(store, "store");
        this.key = Objects.requireNonNull(key, "key");
        this.handle = store.handle(key, new PolicyCodec());
        this.diagnostics = new PolicyDiagnostics(Objects.requireNonNull(sink, "sink"));
        this.batchStore = store;
    }

    public PolicyStore(StoreHandle<PolicyRules> handle, DataKey key, PolicyDiagnostics diagnostics) {
        this.handle = Objects.requireNonNull(handle, "handle");
        this.key = Objects.requireNonNull(key, "key");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.batchStore = null;
    }

    public synchronized PolicyStore load(long tick) {
        if (state == State.LOADING) return this;
        state = State.LOADING;
        loadedAtTick = Math.max(0L, tick);
        try {
            Optional<PolicyRules> loaded = handle.load();
            if (loaded == null) {
                rules = PolicyRules.empty();
                checksum = null;
                state = State.READY;
                lastCode = "";
                return this;
            }
            if (loaded.isPresent()) {
                rules = loaded.get();
                checksum = checksumOf(rules);
            } else {
                rules = PolicyRules.empty();
                checksum = null;
            }
            state = State.READY;
            lastCode = "";
        } catch (DataStoreException failure) {
            quarantine(failure.code());
        } catch (DataCodecException corrupt) {
            quarantine("RTS-DATA-002");
        } catch (RuntimeException failed) {
            rules = PolicyRules.empty();
            checksum = null;
            state = State.READ_ONLY;
            lastCode = PolicyCodes.READ_ONLY_OR_CORRUPT;
            diagnostics.code(lastCode, PolicyCodes.READ_ONLY_MESSAGE_KEY, key.kind(), null, key.dimension());
        }
        return this;
    }

    /**
     * P018-proven public P009 derivation: StoreHandle.load returns only the decoded value, so
     * recompute the envelope checksum from the canonical exact payload with fixed metadata.
     */
    private String checksumOf(PolicyRules value) {
        PolicyCodec codec = new PolicyCodec();
        String kind = key.kind();
        String scopeText = ScopeKey.of(key.scope()).value();
        byte[] encoded = EnvelopeCodec.encode(codec, kind, scopeText, value, "1970-01-01T00:00:00Z");
        return EnvelopeCodec.decode(encoded, codec, kind, scopeText).checksum();
    }

    private void quarantine(String underlying) {
        rules = PolicyRules.empty();
        checksum = null;
        state = State.READ_ONLY;
        lastCode = PolicyCodes.READ_ONLY_OR_CORRUPT;
        diagnostics.code(lastCode, PolicyCodes.READ_ONLY_MESSAGE_KEY, key.kind(), null, key.dimension());
    }

    /** Writes only from READY with the store's expected checksum; on failure retains the old rules. */
    public synchronized boolean save(PolicyRules candidate) {
        if (state != State.READY) {
            lastCode = PolicyCodes.READ_ONLY_OR_CORRUPT;
            return false;
        }
        if (candidate == null) {
            lastCode = PolicyCodes.INVALID_PARAMETER;
            return false;
        }
        try {
            String next = handle.save(candidate, checksum);
            if (next == null) {
                lastCode = PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED;
                return false;
            }
            rules = candidate;
            checksum = next;
            lastCode = "";
            return true;
        } catch (RuntimeException failure) {
            lastCode = PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED;
            diagnostics.code(lastCode, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY, key.kind(), null, key.dimension());
            return false;
        }
    }

    public synchronized State state() {
        return state;
    }

    public synchronized PolicyRules rules() {
        return rules;
    }

    public synchronized String checksum() {
        return checksum;
    }

    public synchronized String lastCode() {
        return lastCode;
    }

    DataStore dataStore() {
        return batchStore;
    }

    /** Called only after P009 StoreBatch.commit succeeded for this exact candidate. */
    synchronized boolean adoptBatchSaved(PolicyRules candidate) {
        if (state != State.READY || candidate == null) return false;
        rules = candidate;
        checksum = checksumOf(candidate);
        lastCode = "";
        return true;
    }

    public DataKey key() {
        return key;
    }

    public long loadedAtTick() {
        return loadedAtTick;
    }

    public synchronized void close() {
        handle.close();
    }
}
