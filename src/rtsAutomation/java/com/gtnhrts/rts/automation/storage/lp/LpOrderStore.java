package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.core.store.CanonicalJson;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * P009 DataStore wrapper for PLAYER+dimension lp-orders records. Never writes files directly,
 * never deletes records; all writes are atomic CAS saves through DataStore. DataStoreException
 * codes are preserved for the tracker. FAIL_CLOSED corruption/over-new errors propagate.
 */
public final class LpOrderStore {

    private final DataStore store;
    private final ScopeId baseScope;
    private final int dimension;
    private final UUID playerId;
    private final LpOrderCodec codec = new LpOrderCodec();

    public LpOrderStore(DataStore store, ScopeId baseScope, int dimension, UUID playerId) {
        this.store = Objects.requireNonNull(store, "store");
        this.baseScope = Objects.requireNonNull(baseScope, "baseScope");
        this.dimension = dimension;
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        if (baseScope.kind() != ScopeKind.SOLO && baseScope.kind() != ScopeKind.MULTIPLAYER) {
            throw new IllegalArgumentException("base scope must be SOLO or MULTIPLAYER");
        }
    }

    public DataKey dataKey(String orderId) {
        if (orderId == null || orderId.isEmpty() || orderId.length() > 64
                || !orderId.matches("[A-Za-z0-9_.:-]+")) {
            throw new IllegalArgumentException("invalid orderId");
        }
        return new DataKey(baseScope.player(playerId), dimension, LpCodes.DATA_KIND, orderId);
    }

    /** Loads one record; corruption/over-new/limit failures propagate as DataStoreException. */
    public Optional<LpOrderRecord> load(String orderId) {
        StoreHandle<LpOrderRecord> handle = store.handle(dataKey(orderId), codec);
        try {
            return handle.load();
        } finally {
            handle.close();
        }
    }

    /**
     * Saves through DataStore with CAS. expectedChecksum=null is insert-only; non-null requires
     * the exact current payload checksum. Returns the new checksum or propagates DATA-004/005.
     */
    public String save(LpOrderRecord record, String expectedChecksum) {
        Objects.requireNonNull(record, "record");
        if (!record.playerId().equals(playerId) || !record.worldKey().equals(baseScope.worldKey())) {
            throw new DataStoreException(LpCodes.DATA_004, "lp.order.scope", Map.of("field", "scope"));
        }
        StoreHandle<LpOrderRecord> handle = store.handle(dataKey(record.orderId()), codec);
        try {
            return handle.save(record, expectedChecksum);
        } finally {
            handle.close();
        }
    }

    /** Package-internal canonical payload checksum used for CAS updates of loaded records. */
    String checksumFor(LpOrderRecord record) {
        Objects.requireNonNull(record, "record");
        ScopeId playerScope = baseScope.player(playerId);
        byte[] bytes = CanonicalJson.bytes(codec.encode(new EncodeContext(LpCodes.DATA_KIND,
                playerScope.toString()), record));
        return "sha256:" + EnvelopeCodec.sha256(bytes);
    }
}
