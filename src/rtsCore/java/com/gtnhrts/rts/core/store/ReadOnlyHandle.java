package com.gtnhrts.rts.core.store;

import java.util.Optional;

public interface ReadOnlyHandle<T> extends AutoCloseable {

    Optional<T> load();

    @Override
    void close();
}
