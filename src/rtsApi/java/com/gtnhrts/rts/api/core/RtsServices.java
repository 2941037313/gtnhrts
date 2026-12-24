package com.gtnhrts.rts.api.core;

import java.util.Optional;

public interface RtsServices {

    <T> Optional<T> find(Class<T> type);

    <T> T require(Class<T> type);

    boolean has(Class<?> type);
}
