package com.gtnhrts.rts.api.config;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Objects;
import java.util.Set;

public record ConfigOption(
        String key,
        ConfigType type,
        Object defaultValue,
        Object min,
        Object max,
        Set<ConfigScope> scopes,
        boolean secret,
        boolean restartRequired,
        ModuleId owner,
        String labelKey) {

    public ConfigOption {
        Objects.requireNonNull(key, "key");
        // P008 module ids allow '-', and enabled keys embed the module id as a segment.
        if (!key.matches("[a-z][A-Za-z0-9_-]*(\\.[a-z][A-Za-z0-9_-]*)+")) {
            throw new IllegalArgumentException("config key must be dotted camel-case segments starting lower-case");
        }
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(defaultValue, "defaultValue");
        Objects.requireNonNull(scopes, "scopes");
        Set<ConfigScope> copiedScopes = Set.copyOf(scopes);
        if (copiedScopes.isEmpty()) {
            throw new IllegalArgumentException("config scopes must not be empty");
        }
        scopes = copiedScopes;
        Objects.requireNonNull(owner, "owner");
        if (!key.startsWith("rts." + owner.value() + ".")) {
            throw new IllegalArgumentException("config key must carry the rts.<owner>. prefix");
        }
        Objects.requireNonNull(labelKey, "labelKey");
        if (secret != (type == ConfigType.SECRET)) {
            throw new IllegalArgumentException("secret flag must match ConfigType.SECRET");
        }
    }
}
