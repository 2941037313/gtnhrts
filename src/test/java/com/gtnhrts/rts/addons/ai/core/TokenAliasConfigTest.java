package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.addons.ai.http.AiHttpServer;
import com.gtnhrts.rts.api.config.*;
import com.gtnhrts.rts.core.module.config.SecretStore;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TokenAliasConfigTest {
    private static final String STRONG_CANONICAL = "gH7kL9mN2pQ4rS6tV8wX3yZ5aB7cD9eF";
    private static final String STRONG_LEGACY = "mK4pR8sT2vW6xY9zA3cE7gJ5nQ1uB8dF";
    private static class Store implements SecretStore {
        final Map<String,String> values = new LinkedHashMap<>();
        public boolean isConfigured(String key) { String v = values.get(key); return v != null && !v.isEmpty(); }
        public String read(String key) { return values.get(key); }
        public void write(String key, String value) { values.put(key, value); }
        public void delete(String key) { values.remove(key); }
    }
    private static final class Cfg implements ConfigService {
        final Store store; Cfg(Store store) { this.store = store; }
        public ConfigSnapshot snapshot() { return new ConfigSnapshot(1, Map.of()); }
        public <T> T value(String key, Class<T> type) { return null; }
        public boolean secretConfigured(String key) { return store.isConfigured(key); }
        public ConfigUpdate set(String key, Object value) { throw new UnsupportedOperationException(); }
        public void reload() {}
    }
    private static Map<String,String> values(String canonical, String legacy) {
        Map<String,String> map = new LinkedHashMap<>();
        if (canonical != null) map.put(AiCoreConfig.LOCAL_TOKEN_KEY, canonical);
        if (legacy != null) map.put(AiCoreConfig.LEGACY_HTTP_TOKEN_KEY, legacy);
        return map;
    }
    @Test void configOnlyPresenceChecksCanonicalAndLegacyAliasWithoutClaimingStrength() {
        for (var entry : List.of(Map.entry(values(null, null), false), Map.entry(values(STRONG_CANONICAL, null), true),
                Map.entry(values(null, STRONG_LEGACY), true), Map.entry(values(STRONG_CANONICAL, STRONG_LEGACY), true),
                Map.entry(values("", STRONG_LEGACY), true), Map.entry(values(null, ""), false),
                Map.entry(values("weak", STRONG_LEGACY), true))) {
            Store store = new Store(); store.values.putAll(entry.getKey());
            assertEquals(entry.getValue(), new AiCoreConfig(new Cfg(store)).read().localTokenConfigured(), entry.getKey().toString());
        }
        AiCoreConfig.Settings result = new AiCoreConfig(new Cfg(new Store())).read();
        assertFalse(result.localTokenConfigured()); assertFalse(result.toString().contains(STRONG_CANONICAL));
    }
    @Test void exactSecretProbeMatchesP132StartupForCanonicalLegacyBothBlankWeakAndAbsent() {
        record Scenario(String name, String canonical, String legacy, boolean configured, boolean starts) {}
        List<Scenario> scenarios = List.of(
                new Scenario("absent", null, null, false, false),
                new Scenario("canonical strong only", STRONG_CANONICAL, null, true, true),
                new Scenario("legacy strong only", null, STRONG_LEGACY, true, true),
                new Scenario("both canonical wins", STRONG_CANONICAL, STRONG_LEGACY, true, true),
                new Scenario("blank canonical falls back to legacy", " ", STRONG_LEGACY, true, true),
                new Scenario("empty canonical falls back to legacy", "", STRONG_LEGACY, true, true),
                new Scenario("weak canonical + strong legacy not rescued", "weak", STRONG_LEGACY, true, false),
                new Scenario("weak canonical only exists but does not start", "weak", null, true, false),
                new Scenario("whitespace canonical only is not configured", "   ", null, false, false),
                new Scenario("empty legacy alone is not configured", null, "", false, false));
        for (Scenario s : scenarios) {
            Store store = new Store(); store.values.putAll(values(s.canonical(), s.legacy()));
            AiCoreConfig.Settings settings = new AiCoreConfig(new Cfg(store), store).read();
            assertEquals(s.configured(), settings.localTokenConfigured(), s.name() + " configured");
            AiHttpServer server = new AiHttpServer(true, true, 0, store, e -> {});
            try {
                assertEquals(s.starts(), server.start(), s.name() + " P132 startup");
                assertEquals(s.starts(), server.running(), s.name() + " running");
                if (s.starts()) assertTrue(server.port() > 0, s.name() + " bound");
                else assertEquals(-1, server.port(), s.name() + " no bind");
            } finally { server.close(); }
            assertFalse(settings.toString().contains(STRONG_CANONICAL)); assertFalse(settings.toString().contains(STRONG_LEGACY));
        }
    }
    @Test void secretReadFailureFallsBackWithoutLeakingOrDeletingOtherConfig() {
        Store original = new Store(); original.values.put(AiCoreConfig.LEGACY_HTTP_TOKEN_KEY, STRONG_LEGACY);
        Store failingCanonical = new Store() {
            @Override public String read(String key) { if (key.equals(AiCoreConfig.LOCAL_TOKEN_KEY)) throw new IllegalStateException("synthetic secret failure"); return super.read(key); }
        };
        failingCanonical.values.put(AiCoreConfig.LEGACY_HTTP_TOKEN_KEY, STRONG_LEGACY);
        AiCoreConfig.Settings settings = new AiCoreConfig(new Cfg(original), failingCanonical).read();
        assertTrue(settings.localTokenConfigured());
        assertFalse(settings.toString().contains(STRONG_LEGACY));
        assertFalse(settings.toString().contains("synthetic secret failure"));
    }
}
