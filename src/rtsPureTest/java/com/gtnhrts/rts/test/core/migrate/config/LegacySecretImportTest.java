package com.gtnhrts.rts.test.core.migrate.config;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.migrate.config.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LegacySecretImportTest {
    @Test
    void plaintextSecretsOnlyEnterSecretStoreAndNeverReportsOrCfg() throws Exception {
        var h = new LegacyConfigDryRunTest.Harness();
        String token = "TEST_ONLY_RAW_TOKEN_SENTINEL_145";
        String apiKey = "TEST_ONLY_RAW_APIKEY_SENTINEL_145_EXAMPLE";
        LegacyConfigReport plan = h.mapper.plan("secret-plan", 10, List.of(
                new LegacyConfigValue("B:aiToken", token, "legacy-cfg"),
                new LegacyConfigValue("ai.aiApiKey", apiKey, "legacy-cfg"),
                new LegacyConfigValue("ai.aiLocalServerPort", "26000", "legacy-cfg"),
                new LegacyConfigValue("ai.aiModel", "custom-model", "legacy-cfg"),
                new LegacyConfigValue("myToken", "unknown-token-MUST-BE-REDACTED-145", "legacy-cfg")));
        assertEquals(2, plan.count(LegacyConfigReport.Status.SECRET_MIGRATE));
        assertEquals(2, plan.count(LegacyConfigReport.Status.MIGRATE));
        assertEquals("custom-model", plan.withStatus(LegacyConfigReport.Status.MIGRATE).stream().filter(e -> e.newKey().equals("rts.ai.core.model")).findFirst().orElseThrow().value());
        assertEquals(26000, plan.withStatus(LegacyConfigReport.Status.MIGRATE).stream().filter(e -> e.newKey().equals("rts.ai.core.port")).findFirst().orElseThrow().value());
        assertTrue(plan.withStatus(LegacyConfigReport.Status.SECRET_MIGRATE).stream().allMatch(e -> e.value() == null && e.secret()));
        for (String output : List.of(plan.summaryJson(), plan.unknownKeysJson())) {
            assertFalse(output.contains(token)); assertFalse(output.contains(apiKey));
            assertFalse(output.contains("unknown-token-MUST-BE-REDACTED-145"));
        }
        assertTrue(plan.unknownKeys().containsKey("myToken"));
        assertEquals("***", plan.unknownKeys().get("myToken"));
        assertTrue(h.ops.files().isEmpty(), "dry-run must not write cfg or secrets");

        LegacyConfigReport applied = h.mapper.apply(plan, true);
        assertEquals(2, applied.count(LegacyConfigReport.Status.SECRET_APPLIED));
        assertEquals(2, applied.count(LegacyConfigReport.Status.APPLIED));
        assertTrue(applied.applied());
        assertEquals(token, h.secrets.read("rts.ai.token"));
        assertEquals(apiKey, h.secrets.read("rts.ai.apiKey"));
        assertEquals("custom-model", h.config.value("rts.ai.core.model", String.class));
        assertEquals(26000, h.config.value("rts.ai.core.port", Integer.class));
        assertFalse(applied.summaryJson().contains(token));
        assertFalse(applied.summaryJson().contains(apiKey));
        String secretRoot = "config/gtnhrts/r2/secrets/";
        int secretFiles = 0;
        for (Map.Entry<String, String> file : h.ops.files().entrySet()) {
            if (file.getKey().startsWith(secretRoot)) { secretFiles++; continue; }
            assertFalse(file.getValue().contains(token), "non-secret file leaked token: " + file.getKey());
            assertFalse(file.getValue().contains(apiKey), "non-secret file leaked apiKey: " + file.getKey());
        }
        assertTrue(secretFiles >= 2);
        assertFalse(h.ops.files().getOrDefault("config/gtnhrts-r2.cfg", "").contains(token));
        assertFalse(h.ops.files().getOrDefault("config/gtnhrts-r2.cfg", "").contains(apiKey));
        assertFalse(h.config.snapshot().values().values().stream().anyMatch(v -> token.equals(v) || apiKey.equals(v)));

        LegacyConfigReport again = h.mapper.plan("secret-again", 11, List.of(
                new LegacyConfigValue("ai.aiLocalServerToken", token, "legacy-cfg"),
                new LegacyConfigValue("ai.aiApiKey", apiKey, "legacy-cfg"),
                new LegacyConfigValue("ai.aiLocalServerToken", "", "legacy-cfg")));
        assertEquals(2, again.count(LegacyConfigReport.Status.SECRET_EXISTS));
        assertEquals(1, again.count(LegacyConfigReport.Status.SECRET_MISSING));
        assertFalse(again.summaryJson().contains(token));
        LegacyConfigReport appliedAgain = h.mapper.apply(again, true);
        assertEquals(2, appliedAgain.count(LegacyConfigReport.Status.SECRET_EXISTS));
        assertEquals(token, h.secrets.read("rts.ai.token"));
        assertEquals(apiKey, h.secrets.read("rts.ai.apiKey"));

        LegacyConfigReport rolled = h.mapper.rollback(applied);
        assertTrue(rolled.rolledBack());
        assertEquals(4, rolled.count(LegacyConfigReport.Status.ROLLED_BACK));
        assertFalse(h.secrets.isConfigured("rts.ai.token"));
        assertFalse(h.secrets.isConfigured("rts.ai.apiKey"));
        assertEquals("gpt-4o-mini", h.config.value("rts.ai.core.model", String.class));
        assertEquals(25575, h.config.value("rts.ai.core.port", Integer.class));
        assertFalse(rolled.summaryJson().contains(token));
        assertThrows(IllegalStateException.class, () -> h.mapper.rollback(applied));
    }
}
