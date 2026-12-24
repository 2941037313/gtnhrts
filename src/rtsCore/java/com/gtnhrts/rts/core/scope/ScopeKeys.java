package com.gtnhrts.rts.core.scope;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import java.util.Objects;

/** Validation helpers for the single canonical scope key representation. */
public final class ScopeKeys {

    private ScopeKeys() {}

    public static ScopeKey of(ScopeId id) {
        return ScopeKey.of(Objects.requireNonNull(id, "id"));
    }

    public static boolean valid(ScopeKey key) {
        if (key == null) {
            return false;
        }
        String value = key.value();
        return value.equals("global")
                || value.matches("solo/s_[a-z0-9-]{1,64}-[0-9a-f]{8}")
                || value.matches("multi/m_[0-9a-f]{16}")
                || value.matches("(solo/s_[a-z0-9-]{1,64}-[0-9a-f]{8}|multi/m_[0-9a-f]{16})/players/[0-9a-f-]{36}");
    }

    public static boolean matches(ScopeKind kind, ScopeKey key) {
        if (kind == null || key == null) {
            return false;
        }
        return switch (kind) {
            case GLOBAL -> key.value().equals("global");
            case SOLO -> key.value().startsWith("solo/s_") && !key.value().contains("/players/");
            case MULTIPLAYER -> key.value().startsWith("multi/m_") && !key.value().contains("/players/");
            case PLAYER -> key.value().matches("(solo|multi)/[^/]+/players/[0-9a-f-]{36}");
        };
    }
}
