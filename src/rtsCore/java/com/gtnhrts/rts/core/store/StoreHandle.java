package com.gtnhrts.rts.core.store;

import java.util.Optional;

public interface StoreHandle<T> {

    Optional<T> load();

    String save(T value, String expectedChecksum);

    Backup backup(String reason);

    void delete(String expectedChecksum);

    void close();
}
