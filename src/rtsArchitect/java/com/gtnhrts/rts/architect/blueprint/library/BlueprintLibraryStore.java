package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.store.*;
import java.util.*;

/** P009 persistence adapter: only DataStore handles/batches/backups/recovery, never direct file I/O. */
public final class BlueprintLibraryStore {
    public static final ScopeId GLOBAL = ScopeId.global();
    private static final String STAMP = "1970-01-01T00:00:00Z";
    private static final String SCOPE = ScopeKey.of(GLOBAL).value();
    private final DataStore store;
    private final BlueprintLibraryCodec codec = new BlueprintLibraryCodec();
    private final Codec<Blueprint> contentCodec;
    private final StoreHandle<BlueprintLibrary> indexHandle;
    public BlueprintLibraryStore(DataStore store) {
        this.store = Objects.requireNonNull(store, "store");
        this.contentCodec = codec.contentCodec();
        this.indexHandle = store.handle(indexKey(), codec);
    }
    public static DataKey indexKey() { return new DataKey(GLOBAL, DataKey.NO_DIMENSION, "blueprint-index", "index"); }
    public static DataKey contentKey(String name) {
        Objects.requireNonNull(name, "name");
        return new DataKey(GLOBAL, DataKey.NO_DIMENSION, "blueprints", name);
    }
    public DataStore dataStore() { return store; }
    public BlueprintLibraryCodec codec() { return codec; }
    public record LoadResult(BlueprintLibrary library, String checksum, boolean present, boolean quarantined,
            String errorCode, String errorMessageKey, Set<String> orphanAssets) { }
    public record ContentLoad(boolean ok, boolean present, Blueprint blueprint, String checksum,
            String errorCode, String errorMessageKey) { }
    public record ContentPut(String name, Blueprint value, Blueprint expectedExisting) {
        public ContentPut {
            if (name == null || !name.matches("[a-z0-9][a-z0-9._-]{0,63}")) throw new IllegalArgumentException("invalid content key name");
            Objects.requireNonNull(value, "value");
        }
    }
    public record SaveResult(boolean success, String code, String messageKey, String changeSetId, int appliedCount) {
        public static SaveResult ok(String changeSetId, int appliedCount) {
            return new SaveResult(true, "", "", changeSetId == null ? "" : changeSetId, appliedCount);
        }
        public static SaveResult failure(String code, String messageKey) {
            return new SaveResult(false, code == null ? "" : code, messageKey == null ? "" : messageKey, "", 0);
        }
    }
    public LoadResult load() {
        try {
            Optional<BlueprintLibrary> loaded = indexHandle.load();
            if (loaded.isEmpty()) return new LoadResult(BlueprintLibrary.empty(), null, false, false, "", "", Set.of());
            BlueprintLibrary library = loaded.get();
            long indexBytes = indexBytes(library);
            if (indexBytes > BlueprintLibraryLimits.MAX_INDEX_BYTES) {
                return new LoadResult(BlueprintLibrary.empty(), null, true, true, LibraryCodes.QUOTA_EXCEEDED,
                        LibraryCodes.QUOTA_EXCEEDED_KEY, Set.of());
            }
            Set<String> orphans = computeOrphans(library.index());
            return new LoadResult(library, checksumOf(codec, indexKey(), library), true, false, "", "", orphans);
        } catch (DataStoreException failure) {
            return new LoadResult(BlueprintLibrary.empty(), null, false, true, failure.code(), failure.messageKey(), Set.of());
        } catch (RuntimeException failure) {
            return new LoadResult(BlueprintLibrary.empty(), null, false, true, "RTS-DATA-002", "rts.core.data.diag.corrupt", Set.of());
        }
    }
    public Set<String> computeOrphans(BlueprintLibraryIndex index) {
        Set<String> referenced = new HashSet<>();
        for (BlueprintAsset asset : index.assets().values()) {
            referenced.add(asset.meta().assetId());
            for (BlueprintVersion version : asset.versions()) {
                if (version.version() != asset.currentVersion()) referenced.add(asset.meta().assetId() + ".v" + version.version());
            }
        }
        TreeSet<String> orphans = new TreeSet<>();
        for (String name : listContentNames()) if (!referenced.contains(name)) orphans.add(name);
        return orphans;
    }
    public List<String> listContentNames() {
        ArrayList<String> names = new ArrayList<>();
        for (DataKey key : store.list(GLOBAL, DataKey.NO_DIMENSION, "blueprints")) names.add(key.name());
        Collections.sort(names);
        return List.copyOf(names);
    }
    public ContentLoad loadContent(String name) {
        DataKey key = contentKey(name);
        StoreHandle<Blueprint> handle = store.handle(key, contentCodec);
        try {
            Optional<Blueprint> loaded = handle.load();
            if (loaded.isEmpty()) return new ContentLoad(true, false, null, null, "", "");
            Blueprint value = loaded.get();
            return new ContentLoad(true, true, value, checksumOf(contentCodec, key, value), "", "");
        } catch (DataStoreException failure) {
            return new ContentLoad(false, false, null, null, failure.code(), failure.messageKey());
        } catch (RuntimeException failure) {
            return new ContentLoad(false, false, null, null, "RTS-DATA-002", "rts.core.data.diag.corrupt");
        } finally { handle.close(); }
    }
    public SaveResult saveIndex(BlueprintLibrary candidate, String expectedChecksum) {
        try {
            long bytes = indexBytes(candidate);
            if (bytes > BlueprintLibraryLimits.MAX_INDEX_BYTES) {
                return SaveResult.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY);
            }
            String checksum = indexHandle.save(candidate, expectedChecksum);
            return checksum == null ? SaveResult.failure("RTS-DATA-004", "rts.core.data.diag.io") : SaveResult.ok("", 1);
        } catch (DataStoreException failure) {
            return mapFailure(failure);
        } catch (RuntimeException failure) {
            return SaveResult.failure("RTS-DATA-004", "rts.core.data.diag.io");
        }
    }
    public SaveResult commit(BlueprintLibrary candidate, String expectedIndexChecksum, List<ContentPut> contentPuts) {
        try {
            if (indexBytes(candidate) > BlueprintLibraryLimits.MAX_INDEX_BYTES) {
                return SaveResult.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY);
            }
            StoreBatch batch = store.batch(GLOBAL);
            try {
                batch.put(indexKey(), codec, candidate, expectedIndexChecksum);
                for (ContentPut put : contentPuts) {
                    DataKey key = contentKey(put.name());
                    String expected = put.expectedExisting() == null ? null : checksumOf(contentCodec, key, put.expectedExisting());
                    batch.put(key, contentCodec, put.value(), expected);
                }
                StoreBatch.BatchResult committed = batch.commit();
                return SaveResult.ok(committed.changeSetId(), committed.appliedCount());
            } catch (DataStoreException failure) {
                batch.cancel();
                return mapFailure(failure);
            } catch (RuntimeException failure) {
                batch.cancel();
                return SaveResult.failure("RTS-DATA-004", "rts.core.data.diag.walFailed");
            }
        } catch (DataStoreException failure) {
            return mapFailure(failure);
        } catch (RuntimeException failure) {
            return SaveResult.failure("RTS-DATA-004", "rts.core.data.diag.walFailed");
        }
    }
    public SaveResult deleteContent(String name) {
        DataKey key = contentKey(name);
        StoreHandle<Blueprint> handle = store.handle(key, contentCodec);
        try {
            Optional<Blueprint> current = handle.load();
            if (current.isEmpty()) return SaveResult.ok("", 0);
            String expected = checksumOf(contentCodec, key, current.get());
            handle.delete(expected);
            return SaveResult.ok("", 1);
        } catch (DataStoreException failure) {
            return mapFailure(failure);
        } catch (RuntimeException failure) {
            return SaveResult.failure("RTS-DATA-004", "rts.core.data.diag.deleteFailed");
        } finally { handle.close(); }
    }
    public List<Backup> backups(DataKey key) { return store.backups(key); }
    public List<Backup> indexBackups() { return store.backups(indexKey()); }
    public List<Backup> contentBackups(String name) { return store.backups(contentKey(name)); }
    public Optional<Backup> backupIndex(String reason) {
        try { return Optional.ofNullable(indexHandle.backup(reason == null ? "" : reason)); }
        catch (RuntimeException failure) { return Optional.empty(); }
    }
    public Optional<Backup> backupContent(String name, String reason) {
        StoreHandle<Blueprint> handle = store.handle(contentKey(name), contentCodec);
        try {
            return Optional.ofNullable(handle.backup(reason == null ? "" : reason));
        } catch (RuntimeException failure) { return Optional.empty(); }
        finally { handle.close(); }
    }
    public RecoveryResult recover(DataKey key, Backup backup) {
        if (backup == null) return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.badBackup");
        return store.recover(key, RecoveryAction.RESTORE_BACKUP, backup);
    }
    public void recoverJournal() { store.recoverJournal(); }
    public void close() { indexHandle.close(); }
    public long indexBytes(BlueprintLibrary library) {
        try {
            return EnvelopeCodec.encode(codec, indexKey().kind(), SCOPE, library, STAMP).length;
        } catch (DataStoreException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            return Long.MAX_VALUE;
        }
    }
    public long contentBytes(Blueprint blueprint) {
        try {
            return EnvelopeCodec.encode(contentCodec, "blueprints", SCOPE, blueprint, STAMP).length;
        } catch (RuntimeException failure) {
            return Long.MAX_VALUE;
        }
    }
    public String contentDigest(Blueprint blueprint) {
        byte[] encoded = EnvelopeCodec.encode(contentCodec, "blueprints", SCOPE, blueprint, STAMP);
        return EnvelopeCodec.decode(encoded, contentCodec, "blueprints", SCOPE).checksum();
    }
    private <T> String checksumOf(Codec<T> target, DataKey key, T value) {
        byte[] encoded = EnvelopeCodec.encode(target, key.kind(), SCOPE, value, STAMP);
        return EnvelopeCodec.decode(encoded, target, key.kind(), SCOPE).checksum();
    }
    private static SaveResult mapFailure(DataStoreException failure) {
        if ("RTS-DATA-005".equals(failure.code())) {
            return SaveResult.failure(LibraryCodes.REVISION_CONFLICT, LibraryCodes.REVISION_CONFLICT_KEY);
        }
        return SaveResult.failure(failure.code(), failure.messageKey());
    }
}
