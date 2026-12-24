package com.gtnhrts.rts.core.module.config;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/** Stores one secret per owner/key file under the secret root; missing or unreadable means unconfigured. */
public final class FileSecretStore implements SecretStore {

    public static final String DEFAULT_ROOT = "config/gtnhrts/r2/secrets";

    private final ConfigFileOps ops;
    private final String root;

    public FileSecretStore(ConfigFileOps ops) {
        this(ops, DEFAULT_ROOT);
    }

    public FileSecretStore(ConfigFileOps ops, String root) {
        this.ops = Objects.requireNonNull(ops, "ops");
        this.root = Objects.requireNonNull(root, "root");
    }

    public String pathFor(String key) {
        Objects.requireNonNull(key, "key");
        String[] parts = key.split("\\.", -1);
        String owner = parts.length > 1 ? safe(parts[1]) : "unknown";
        String safeKey = safe(key);
        return root + "/" + owner + "/" + safeKey + ".secret";
    }

    private static String safe(String text) {
        return text.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    @Override
    public boolean isConfigured(String key) {
        try {
            String value = read(key);
            return value != null && !value.isEmpty();
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    @Override
    public String read(String key) throws IOException {
        Optional<String> value = ops.read(pathFor(key));
        return value.orElse(null);
    }

    @Override
    public void write(String key, String value) throws IOException {
        Objects.requireNonNull(value, "value");
        ops.writeSecret(pathFor(key), value);
    }

    @Override
    public void delete(String key) throws IOException {
        ops.delete(pathFor(key));
    }
}
