package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.store.DataStore;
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
    private State state = State.UNLOADED;
    private PolicyRules rules = PolicyRules.empty();
    private String checksum;
    private String lastCode = "";
    private long loadedAtTick;

    public PolicyStore(DataStore store, DataKey key, DiagnosticSink sink) {
        this(store.handle(Objects.requireNonNull(key, "key"), new PolicyCodec()), key,
                new PolicyDiagnostics(Objects.requireNonNull(sink, "sink")));
    }

    public PolicyStore(StoreHandle<PolicyRules> handle, DataKey key, PolicyDiagnostics diagnostics) {
        this.handle = Objects.requireNonNull(handle, "handle");
        this.key = Objects.requireNonNull(key, "key");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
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
            rules = loaded.orElseGet(PolicyRules::empty);
            checksum = null; // Only a following save() return exposes the current checksum.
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
