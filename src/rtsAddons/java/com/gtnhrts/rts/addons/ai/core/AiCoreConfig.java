package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.config.ConfigService;
import java.util.Objects;

/** Read-only adapter for P145-adjudicated four-segment keys; defaults closed, secrets as existence only. */
public final class AiCoreConfig {
    public static final String ENABLED = "rts.ai.core.enabled";
    public static final String MODEL = "rts.ai.core.model";
    public static final String MAX_TOOL_ROUNDS = "rts.ai.core.maxToolRounds";
    public static final String PORT = "rts.ai.core.port";
    public record Settings(boolean enabled, String model, int maxToolRounds, int port,
            boolean apiKeyConfigured, boolean localTokenConfigured) {}
    private final ConfigService config;
    public AiCoreConfig(ConfigService config) { this.config = Objects.requireNonNull(config, "config"); }
    public Settings read() {
        try {
            boolean enabled = Boolean.TRUE.equals(config.value(ENABLED, Boolean.class));
            String model = config.value(MODEL, String.class);
            if (model == null || model.isBlank() || model.length() > 128) model = "gpt-4o-mini";
            Integer rounds = config.value(MAX_TOOL_ROUNDS, Integer.class);
            int maxRounds = rounds == null ? 6 : Math.max(1, Math.min(16, rounds));
            Integer port = config.value(PORT, Integer.class);
            int safePort = port == null || port < 1024 || port > 65535 ? 25575 : port;
            return new Settings(enabled, model, maxRounds, safePort,
                    config.secretConfigured("rts.ai.apiKey"), config.secretConfigured("rts.ai.token"));
        } catch (RuntimeException unavailable) {
            return new Settings(false, "gpt-4o-mini", 6, 25575, false, false);
        }
    }
    public boolean enabled() { return read().enabled(); }
}
