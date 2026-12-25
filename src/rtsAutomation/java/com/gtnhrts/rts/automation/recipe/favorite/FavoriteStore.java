package com.gtnhrts.rts.automation.recipe.favorite;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodec;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.FailurePolicy;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Single-dataset P009 adapter for favorites. Missing means an empty list, while corrupt, too-new
 * or over-limit data becomes READ_ONLY with an empty in-memory default and never writes/overwrites
 * the original file. P009 owns quarantine, atomic write, backups and CAS.
 */
public final class FavoriteStore {

    public static final String KIND = FavoriteCodec.KIND;
    public static final String NAME = "favorites";
    public static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;

    public enum State {
        UNLOADED,
        READY,
        READ_ONLY,
        FAILED
    }

    private final DataStore dataStore;
    private final DataKey key;
    private final StoreHandle<FavoriteList> handle;
    private final FavoriteDiagnostics diagnostics;
    private State state = State.UNLOADED;
    private FavoriteList list = FavoriteList.empty();
    private String checksum;
    private String lastCode = "";
    private String underlyingCode = "";

    public FavoriteStore(DataStore dataStore, ScopeId scope, DiagnosticSink sink) {
        this(dataStore, key(scope), new FavoriteDiagnostics(sink));
    }

    public FavoriteStore(DataStore dataStore, DataKey key, DiagnosticSink sink) {
        this(dataStore, key, new FavoriteDiagnostics(sink));
    }

    private FavoriteStore(DataStore dataStore, DataKey key, FavoriteDiagnostics diagnostics) {
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
        this.key = Objects.requireNonNull(key, "key");
        this.handle = dataStore.handle(key, new FavoriteCodec());
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    /**
     * Module-scoped kind metadata. A composition owner registers this with P009's mutable
     * KindRegistry; this class never registers global state itself. GLOBAL and PLAYER are
     * separate C09 scopes and files, so favorites cannot cross player/server boundaries.
     */
    public static KindSpec kindSpec() {
        return new KindSpec(KIND, Set.of(ScopeKind.GLOBAL, ScopeKind.PLAYER), false,
                FailurePolicy.QUARANTINE, "automation", false, MAX_FILE_BYTES, 2);
    }

    public static void registerKind(KindRegistry registry) {
        Objects.requireNonNull(registry, "registry").register(kindSpec());
    }

    public static DataKey key(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        if (scope.kind() != ScopeKind.GLOBAL && scope.kind() != ScopeKind.PLAYER) {
            throw new IllegalArgumentException("favorites require GLOBAL or PLAYER scope");
        }
        return new DataKey(scope, DataKey.NO_DIMENSION, KIND, NAME);
    }

    public synchronized FavoriteStore load() {
        try {
            Optional<FavoriteList> loaded = handle.load();
            if (loaded == null) {
                return becomeReadOnly("RTS-DATA-001");
            }
            if (loaded.isPresent()) {
                list = loaded.get();
                checksum = checksumOf(list);
            } else {
                list = FavoriteList.empty();
                checksum = null;
            }
            state = State.READY;
            lastCode = "";
            underlyingCode = "";
        } catch (DataStoreException failure) {
            becomeReadOnly(failure.code());
        } catch (RuntimeException failure) {
            becomeReadOnly("RTS-DATA-001");
        }
        return this;
    }

    /** Re-reads the same P009 key, e.g. after an explicit P009 backup restore. */
    public synchronized FavoriteStore reload() {
        state = State.UNLOADED;
        lastCode = "";
        underlyingCode = "";
        return load();
    }

    private FavoriteStore becomeReadOnly(String underlying) {
        list = FavoriteList.empty();
        checksum = null;
        state = State.READ_ONLY;
        lastCode = FavoriteCodes.READ_ONLY;
        underlyingCode = underlying == null ? "" : underlying;
        diagnostics.code(FavoriteCodes.READ_ONLY, FavoriteCodes.READ_ONLY_KEY, key.kind(), underlying);
        return this;
    }

    /**
     * Derive the envelope checksum from the decoded value with public P009 helpers, because
     * StoreHandle.load only returns the value. Fixed metadata is sufficient: checksum covers the
     * canonical payload only.
     */
    private String checksumOf(FavoriteList value) {
        FavoriteCodec codec = new FavoriteCodec();
        String scopeText = ScopeKey.of(key.scope()).value();
        byte[] encoded = EnvelopeCodec.encode(codec, key.kind(), scopeText, value,
                "1970-01-01T00:00:00Z");
        return EnvelopeCodec.decode(encoded, codec, key.kind(), scopeText).checksum();
    }

    /** Writes only from READY with the current expected checksum; failure retains old state. */
    public synchronized boolean save(FavoriteList candidate) {
        if (state != State.READY) {
            lastCode = FavoriteCodes.READ_ONLY;
            return false;
        }
        if (candidate == null) {
            lastCode = FavoriteCodes.INVALID;
            return false;
        }
        try {
            String next = handle.save(candidate, checksum);
            if (next == null) {
                lastCode = FavoriteCodes.WRITE_FAILED;
                return false;
            }
            list = candidate;
            checksum = next;
            lastCode = "";
            underlyingCode = "";
            return true;
        } catch (DataStoreException failure) {
            lastCode = FavoriteCodes.WRITE_FAILED;
            underlyingCode = failure.code();
            diagnostics.code(FavoriteCodes.WRITE_FAILED, FavoriteCodes.WRITE_FAILED_KEY, key.kind(),
                    failure.code());
            return false;
        } catch (RuntimeException failure) {
            lastCode = FavoriteCodes.WRITE_FAILED;
            underlyingCode = "";
            diagnostics.code(FavoriteCodes.WRITE_FAILED, FavoriteCodes.WRITE_FAILED_KEY, key.kind(),
                    "write");
            return false;
        }
    }

    public synchronized State state() {
        return state;
    }

    public synchronized FavoriteList list() {
        return list;
    }

    public synchronized String checksum() {
        return checksum;
    }

    public synchronized String lastCode() {
        return lastCode;
    }

    public synchronized String underlyingCode() {
        return underlyingCode;
    }

    public DataKey key() {
        return key;
    }

    public DataStore dataStore() {
        return dataStore;
    }

    public synchronized void close() {
        handle.close();
    }
}
