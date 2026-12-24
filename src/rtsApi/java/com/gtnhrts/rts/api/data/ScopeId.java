package com.gtnhrts.rts.api.data;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Scope identity. Keys are deterministic canonical strings; no mutable state. */
public final class ScopeId {

    private static final String DOMAIN = "gtnhrts-r2/scope/v1\0";

    private final ScopeKind kind;
    private final String worldKey;
    private final UUID playerId;

    private ScopeId(ScopeKind kind, String worldKey, UUID playerId) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.worldKey = Objects.requireNonNull(worldKey, "worldKey");
        this.playerId = playerId;
    }

    public static ScopeId global() {
        return new ScopeId(ScopeKind.GLOBAL, "global", null);
    }

    public static ScopeId solo(String saveFolder) {
        Objects.requireNonNull(saveFolder, "saveFolder");
        String slug = saveFolder.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-")
                .replaceAll("-+", "-").replaceAll("^-|-$", "");
        if (slug.isEmpty()) {
            slug = "save";
        }
        String hash = sha256Hex(DOMAIN + "solo\0" + saveFolder);
        return new ScopeId(ScopeKind.SOLO, "solo/s_" + slug + "-" + hash.substring(0, 8), null);
    }

    public static ScopeId multiplayer(String host, int port) {
        Objects.requireNonNull(host, "host");
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("host must not be empty");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port must be in [1, 65535]");
        }
        String hash = sha256Hex(DOMAIN + "multi\0" + normalized + ":" + port);
        return new ScopeId(ScopeKind.MULTIPLAYER, "multi/m_" + hash.substring(0, 16), null);
    }

    /** Derived player scope; valid only for SOLO or MULTIPLAYER scopes. */
    public ScopeId player(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        if (kind != ScopeKind.SOLO && kind != ScopeKind.MULTIPLAYER) {
            throw new IllegalArgumentException("player scope requires a SOLO or MULTIPLAYER base");
        }
        return new ScopeId(ScopeKind.PLAYER, worldKey, uuid);
    }

    public ScopeKind kind() {
        return kind;
    }

    public UUID playerId() {
        return playerId;
    }

    public String worldKey() {
        return worldKey;
    }

    String canonicalKey() {
        if (kind == ScopeKind.PLAYER) {
            return worldKey + "/players/" + playerId.toString().toLowerCase(Locale.ROOT);
        }
        return worldKey;
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ScopeId id && kind == id.kind && worldKey.equals(id.worldKey)
                && Objects.equals(playerId, id.playerId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, worldKey, playerId);
    }

    @Override
    public String toString() {
        return canonicalKey();
    }
}
