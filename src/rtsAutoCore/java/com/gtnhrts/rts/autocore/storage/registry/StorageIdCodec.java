package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockPos;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Frozen P031 storage identity encoding. The only exposed value is a one-way st1 digest; the
 * length-delimited hash input never contains display text and is not recoverable from the id.
 */
public final class StorageIdCodec {

    private static final String DOMAIN = "gtnhrts-r2/storage-id/v1";

    private StorageIdCodec() {
    }

    public static StorageId forBlock(String scopeKey, int dimension, StorageCandidate candidate) {
        Objects.requireNonNull(candidate, "candidate");
        Digest digest = new Digest();
        digest.text("block");
        base(digest, scopeKey, dimension, candidate.anchor(), candidate.providerId());
        return digest.id();
    }

    public static StorageId forNetwork(String scopeKey, int dimension, BlockPos anchor,
            String providerId, String networkKey) {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isEmpty() || providerId.trim().isEmpty()) {
            throw new IllegalArgumentException("providerId must not be empty");
        }
        if (networkKey == null || networkKey.trim().isEmpty()) {
            throw new IllegalArgumentException("networkKey must not be empty");
        }
        Digest digest = new Digest();
        digest.text("network");
        base(digest, scopeKey, dimension, anchor, providerId);
        digest.text(networkKey);
        return digest.id();
    }

    public static StorageId forPlayerInventory(String scopeKey, int dimension, UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        Digest digest = new Digest();
        digest.text("player-inventory");
        digest.text(requireScope(scopeKey));
        digest.integer(dimension);
        digest.text(playerId.toString());
        return digest.id();
    }

    private static void base(Digest digest, String scopeKey, int dimension, BlockPos anchor, String providerId) {
        if (providerId == null || providerId.trim().isEmpty()) {
            throw new IllegalArgumentException("providerId must not be empty");
        }
        digest.text(requireScope(scopeKey));
        digest.integer(dimension);
        digest.integer(anchor.x());
        digest.integer(anchor.y());
        digest.integer(anchor.z());
        digest.text(providerId);
    }

    private static String requireScope(String scopeKey) {
        if (scopeKey == null || scopeKey.trim().isEmpty()) {
            throw new IllegalArgumentException("scopeKey must not be blank");
        }
        return scopeKey;
    }

    private static final class Digest {
        private final MessageDigest sha;

        private Digest() {
            try {
                sha = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("SHA-256 is unavailable", unavailable);
            }
            text(DOMAIN);
        }

        private void integer(int value) {
            sha.update(ByteBuffer.allocate(4).putInt(value).array());
        }

        private void text(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            sha.update(ByteBuffer.allocate(5).put((byte) 1).putInt(bytes.length).array());
            sha.update(bytes);
        }

        private StorageId id() {
            return new StorageId("st1:" + HexFormat.of().formatHex(sha.digest()).substring(0, 32));
        }
    }
}
