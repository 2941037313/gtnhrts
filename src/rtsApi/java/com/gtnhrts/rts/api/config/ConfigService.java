package com.gtnhrts.rts.api.config;

public interface ConfigService {

    ConfigSnapshot snapshot();

    <T> T value(String key, Class<T> type);

    boolean secretConfigured(String key);

    ConfigUpdate set(String key, Object value);

    void reload();
}
