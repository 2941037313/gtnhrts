package com.gtnhrts.rts.api.module;

import java.util.Optional;
import java.util.Set;

public interface ServiceRegistry {

    <T> void register(Class<T> type, T impl, ModuleId owner);

    <T> Optional<T> find(Class<T> type);

    <T> T require(Class<T> type);

    Set<ModuleId> ownersOf(Class<?> type);
}
