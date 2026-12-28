package com.gtnhrts.rts.core.store;

import java.util.Optional;

public interface StoreHandle<T> {

    Optional<T> load();

    /**
     * Checksum of the currently persisted, valid envelope for this handle, without changing
     * stored data or treating an unknown backing store as empty. The default empty value exists
     * only for legacy in-memory/fake handles and means "no checksum support". A real
     * DataStoreImpl handle overrides it after the same schema, codec, scope and checksum
     * validation as load/save; it never returns a backup digest or mutates the file.
     */
    default Optional<String> currentChecksum() {
        return Optional.empty();
    }

    String save(T value, String expectedChecksum);

    Backup backup(String reason);

    void delete(String expectedChecksum);

    void close();
}
