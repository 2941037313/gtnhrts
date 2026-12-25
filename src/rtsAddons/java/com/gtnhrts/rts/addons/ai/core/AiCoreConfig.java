package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.util.Objects;

/** Read-only adapter for P145-adjudicated four-segment keys; defaults closed, secrets as existence only. */
public final class AiCoreConfig {
    public static final String ENABLED = "rts.ai.core.enabled";
    public static final String MODEL = "rts.ai.core.model";
    public static final String MAX_TOOL_ROUNDS = "rts.ai.core.maxToolRounds";
    public static final String PORT = "rts.ai.core.port";
    /** Same canonical key and legacy alias consumed by the loopback HTTP adapter. */
    public static final String LOCAL_TOKEN_KEY = "rts.ai.token";
    public static final String LEGACY_HTTP_TOKEN_KEY = "rts.ai.httpToken";
    public record Settings(boolean enabled, String model, int maxToolRounds, int port,
            boolean apiKeyConfigured, boolean localTokenConfigured) {}
    private final ConfigService config;
    private final SecretStore secrets;
    public AiCoreConfig(ConfigService config) { this(config, null); }
    /** Optional exact probe: distinguishes whitespace/blank values that ConfigService.secretConfigured cannot. */
    public AiCoreConfig(ConfigService config, SecretStore secrets) {
        this.config = Objects.requireNonNull(config, "config"); this.secrets = secrets;
    }
    public Settings read() {
        try {
            boolean enabled = Boolean.TRUE.equals(config.value(ENABLED, Boolean.class));
            String model = config.value(MODEL, String.class);
            if (model == null || model.isBlank() || model.length() > 128) model = "gpt-4o-mini";
            Integer rounds = config.value(MAX_TOOL_ROUNDS, Integer.class);
            int maxRounds = rounds == null ? 6 : Math.max(1, Math.min(16, rounds));
            Integer port = config.value(PORT, Integer.class);
            int safePort = port == null || port < 1024 || port > 65535 ? 25575 : port;
            return new Settings(enabled, model, maxRounds, safePort, configured("rts.ai.apiKey"), localTokenConfigured());
        } catch (RuntimeException unavailable) {
            return new Settings(false, "gpt-4o-mini", 6, 25575, false, false);
        }
    }
    private boolean configured(String key) {
        try { return config.secretConfigured(key); } catch (RuntimeException unavailable) { return false; }
    }
    /**
     * Presence only; never validates/prints token strength. With a SecretStore probe this mirrors P132:
     * a non-blank canonical value wins, otherwise a non-blank legacy alias is used. The ConfigService-only
     * path asks canonical first then legacy and is best-effort for whitespace-only values.
     */
    private boolean localTokenConfigured() {
        if (secrets == null) {
            boolean canonical = configured(LOCAL_TOKEN_KEY);
            return canonical || configured(LEGACY_HTTP_TOKEN_KEY);
        }
        String canonical = readSecret(LOCAL_TOKEN_KEY);
        if (canonical != null && !canonical.isBlank()) return true;
        String legacy = readSecret(LEGACY_HTTP_TOKEN_KEY);
        return legacy != null && !legacy.isBlank();
    }
    private String readSecret(String key) {
        try { return secrets.read(key); } catch (java.io.IOException | RuntimeException unavailable) { return null; }
    }
    public boolean enabled() { return read().enabled(); }
}
