package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.List;

public interface DataStore {

    <T> StoreHandle<T> handle(DataKey key, Codec<T> codec);

    List<DataKey> list(ScopeId scope, int dimension, String kind);

    <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec);

    List<Backup> backups(DataKey key);

    RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup);

    StoreBatch batch(ScopeId scope);

    void recoverJournal();
}
