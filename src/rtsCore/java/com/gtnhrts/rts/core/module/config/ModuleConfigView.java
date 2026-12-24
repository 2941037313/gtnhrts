package com.gtnhrts.rts.core.module.config;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Owner-filtered ConfigService handed to a module through RtsContext. */
public final class ModuleConfigView implements ConfigService {

    private final ConfigServiceImpl delegate;
    private final ModuleId owner;

    ModuleConfigView(ConfigServiceImpl delegate, ModuleId owner) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    @Override
    public ConfigSnapshot snapshot() {
        ConfigSnapshot full = delegate.snapshot();
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : delegate.ownedKeys(owner)) {
            Object value = full.values().get(key);
            if (value != null) {
                values.put(key, value);
            }
        }
        return new ConfigSnapshot(full.revision(), values);
    }

    @Override
    public <T> T value(String key, Class<T> type) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(type, "type");
        if (!owner.value().equals(delegate.ownerOf(key))) {
            return null;
        }
        return delegate.value(key, type);
    }

    @Override
    public boolean secretConfigured(String key) {
        Objects.requireNonNull(key, "key");
        return owner.value().equals(delegate.ownerOf(key)) && delegate.secretConfigured(key);
    }

    @Override
    public ConfigUpdate set(String key, Object value) {
        Objects.requireNonNull(key, "key");
        if (!owner.value().equals(delegate.ownerOf(key))) {
            delegate.emitDenied(owner, key);
            return new ConfigUpdate(false, "RTS-MOD-010", "rts.core.module.configDenied", false,
                    delegate.snapshot().revision());
        }
        return delegate.set(key, value);
    }

    @Override
    public void reload() {
        delegate.reload();
    }
}
