package com.gtnhrts.rts.automation.storage.vanilla;

import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Frozen local storage id codec: v1/&lt;scope&gt;/&lt;KIND&gt;/dim/x/y/z or v1/&lt;scope&gt;/player/uuid. */
public final class VanillaStorageIds {
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._-]+");

    private VanillaStorageIds() {
    }

    public static StorageId encodeBlock(String scopeKey, VanillaKind kind, int dimension,
            int x, int y, int z) {
        validateScope(scopeKey);
        if (kind == null || kind == VanillaKind.PLAYER) {
            throw new IllegalArgumentException("block container kind required");
        }
        if (dimension < -128 || dimension > 127) throw new IllegalArgumentException("dimension");
        return new StorageId("v1/" + scopeKey + "/" + kind.name() + "/" + dimension + "/" + x + "/" + y + "/" + z);
    }

    public static StorageId encodePlayer(String scopeKey, UUID playerUuid) {
        validateScope(scopeKey);
        if (playerUuid == null) throw new IllegalArgumentException("playerUuid");
        return new StorageId("v1/" + scopeKey + "/player/" + playerUuid.toString().toLowerCase(java.util.Locale.ROOT));
    }

    public static Optional<Decoded> decode(StorageId id) {
        if (id == null) return Optional.empty();
        try {
            String[] p = id.value().split("/", -1);
            if (p.length < 4 || !"v1".equals(p[0])) return Optional.empty();
            String scope = p[1];
            validateScope(scope);
            if ("player".equals(p[2])) {
                if (p.length != 4) return Optional.empty();
                UUID uuid = UUID.fromString(p[3]);
                if (!uuid.toString().equals(p[3])) return Optional.empty();
                return Optional.of(new PlayerKey(scope, uuid));
            }
            if (p.length != 7) return Optional.empty();
            VanillaKind kind = VanillaKind.valueOf(p[2]);
            if (kind == VanillaKind.PLAYER) return Optional.empty();
            int dimension = Integer.parseInt(p[3]);
            int x = Integer.parseInt(p[4]);
            int y = Integer.parseInt(p[5]);
            int z = Integer.parseInt(p[6]);
            if (dimension < -128 || dimension > 127) return Optional.empty();
            String canonical = encodeBlock(scope, kind, dimension, x, y, z).value();
            if (!canonical.equals(id.value())) return Optional.empty();
            return Optional.of(new BlockKey(scope, kind, dimension, x, y, z));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private static void validateScope(String scopeKey) {
        if (scopeKey == null || !SCOPE.matcher(scopeKey).matches()
                || scopeKey.equals(".") || scopeKey.equals("..") || scopeKey.contains("..")) {
            throw new IllegalArgumentException("invalid opaque scope token");
        }
    }

    public sealed interface Decoded permits BlockKey, PlayerKey {
    }

    public record BlockKey(String scopeKey, VanillaKind kind, int dimension, int x, int y, int z)
            implements Decoded {
        public BlockKey {
            validateScope(scopeKey);
            Objects.requireNonNull(kind, "kind");
            if (kind == VanillaKind.PLAYER) throw new IllegalArgumentException("kind");
            if (dimension < -128 || dimension > 127) throw new IllegalArgumentException("dimension");
        }
    }

    public record PlayerKey(String scopeKey, UUID playerUuid) implements Decoded {
        public PlayerKey {
            validateScope(scopeKey);
            Objects.requireNonNull(playerUuid, "playerUuid");
        }
    }
}
