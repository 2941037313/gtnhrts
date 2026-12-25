package com.gtnhrts.rts.addons.ai.provider;

import java.net.URI;
import java.util.Locale;
import java.util.Objects;

/** Immutable settings; apiKeyRef names a SecretStore entry and never holds key material. */
public record ProviderConfig(boolean enabled, String url, String model, String apiKeyRef, int connectTimeoutMs,
        int readTimeoutMs, int totalTimeoutMs, int maxResponseBytes, int maxTokens, Double temperature) {
    public ProviderConfig {
        Objects.requireNonNull(url, "url"); Objects.requireNonNull(model, "model"); Objects.requireNonNull(apiKeyRef, "apiKeyRef");
        if (model.isBlank() || model.length() > 128 || !model.matches("[A-Za-z0-9._:/-]+")) throw new IllegalArgumentException("invalid model");
        if (!apiKeyRef.matches("[a-z][A-Za-z0-9_.-]{2,127}")) throw new IllegalArgumentException("invalid apiKeyRef");
        if (connectTimeoutMs < 100 || connectTimeoutMs > 60_000 || readTimeoutMs < 100 || readTimeoutMs > 300_000
                || totalTimeoutMs < 100 || totalTimeoutMs > 600_000) throw new IllegalArgumentException("timeouts out of bounds");
        if (maxResponseBytes < 256 || maxResponseBytes > 8 * 1024 * 1024) throw new IllegalArgumentException("maxResponseBytes out of bounds");
        if (maxTokens < 1 || maxTokens > 32_768) throw new IllegalArgumentException("maxTokens out of bounds");
        if (temperature != null && (!Double.isFinite(temperature) || temperature < 0.0 || temperature > 2.0)) throw new IllegalArgumentException("invalid temperature");
        if (!url.isEmpty()) validateUrl(url);
    }
    public static ProviderConfig defaults() { return new ProviderConfig(false, "", "gpt-4o-mini", "rts.ai.apiKey", 5_000, 30_000, 60_000, 2 * 1024 * 1024, 1024, null); }
    public ProviderConfig enabled(boolean on) { return new ProviderConfig(on, url, model, apiKeyRef, connectTimeoutMs, readTimeoutMs, totalTimeoutMs, maxResponseBytes, maxTokens, temperature); }
    public static void validateUrl(String value) {
        final URI uri;
        try { uri = new URI(value); } catch (Exception invalid) { throw new IllegalArgumentException("invalid url"); }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isBlank() || uri.getUserInfo() != null || uri.getRawUserInfo() != null || uri.getFragment() != null
                || uri.getRawFragment() != null || value.contains("@")) throw new IllegalArgumentException("url credentials/fragment/host refused");
        boolean loopback = host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1") || host.equals("::1") || host.equals("[::1]");
        if (!(scheme.equals("https") || (scheme.equals("http") && loopback))) throw new IllegalArgumentException("HTTPS required except loopback");
        if (uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException("invalid port");
    }
}
